package com.sgutour.catalog.search.service;

import com.sgutour.catalog.search.dto.CachedPage;
import com.sgutour.catalog.search.dto.TourDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Service
public class TourSearchService {
    private static final Logger log = LoggerFactory.getLogger(TourSearchService.class);
    private static final long MAX_RESULT_WINDOW = 10_000L;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Sort STABLE_ORDER = Sort.by(Sort.Direction.ASC, "sortKey");
    private static final String GENERATION_KEY = "sgu-tour:search:v2:generation";
    private static final Set<String> PRICE_BUCKETS = Set.of("under5", "5to10", "10to20", "over20");

    private final TourSearchBackend searchBackend;
    private final RedisTemplate<String, Object> redisTemplate;
    private volatile boolean cacheDirty;

    public record SyncResult(int total, int updated, int deleted) {}

    @Autowired
    public TourSearchService(TourSearchBackend searchBackend,
                             @Autowired(required = false) RedisTemplate<String, Object> redisTemplate) {
        this.searchBackend = searchBackend;
        this.redisTemplate = redisTemplate;
    }

    public SyncResult sync() {
        int total;
        try {
            total = searchBackend.countAll();
        } catch (DataAccessException ex) {
            throw unavailable(ex);
        }
        invalidateCache();
        return new SyncResult(total, total, 0);
    }

    public void invalidateCache() {
        cacheDirty = true;
        if (redisTemplate == null) {
            return;
        }
        try {
            redisTemplate.opsForValue().increment(GENERATION_KEY);
            cacheDirty = false;
        } catch (DataAccessException unavailable) {
            log.debug("Redis unavailable during search cache invalidation: {}", unavailable.getClass().getSimpleName());
        }
    }

    public Page<TourDocument> findAll(int page, int size) {
        PageRequest request = page(page, size);
        String key = prefix() + "all:" + page + ":" + size;
        Page<TourDocument> cached = cached(key, request);
        if (cached != null) return cached;

        Page<TourDocument> result;
        try {
            result = searchBackend.findAll(request);
        } catch (DataAccessException ex) {
            throw unavailable(ex);
        }
        cache(key, result);
        return result;
    }

    public Page<TourDocument> filterByDestinationAndPriceAndDate(
            String destinationLocation,
            String priceRange,
            String departureDate,
            int page,
            int size) {
        return filterByDestinationAndPriceAndDate(destinationLocation, priceRange, departureDate, null, page, size);
    }

    public Page<TourDocument> filterByDestinationAndPriceAndDate(
            String destinationLocation,
            String priceRange,
            String departureDate,
            String keyword,
            int page,
            int size) {
        PageRequest request = page(page, size);
        validatePriceRange(priceRange);
        validateDepartureDate(departureDate);

        String criteriaKey = filterFingerprint(destinationLocation, priceRange, departureDate, keyword);
        String cacheKey = prefix() + "filter:" + criteriaKey + ":" + page + ":" + size;
        Page<TourDocument> cached = cached(cacheKey, request);
        if (cached != null) return cached;

        Page<TourDocument> tourPage;
        try {
            tourPage = searchBackend.search(destinationLocation, priceRange, departureDate, keyword, request);
        } catch (DataAccessException ex) {
            throw unavailable(ex);
        }

        cache(cacheKey, tourPage);
        return tourPage;
    }

    private static void validatePriceRange(String priceRange) {
        if (priceRange == null || priceRange.isEmpty()) return;
        if (!PRICE_BUCKETS.contains(priceRange)) {
            throw new IllegalArgumentException(
                    "Khoảng giá không hợp lệ; chọn một trong: under5, 5to10, 10to20, over20");
        }
    }

    private static void validateDepartureDate(String departureDate) {
        if (departureDate == null || departureDate.isBlank()) return;
        try {
            LocalDate.parse(departureDate.trim());
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("Ngày khởi hành không hợp lệ; định dạng yyyy-MM-dd", ex);
        }
    }

    private static PageRequest page(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Trang phải >= 0; số tour mỗi trang từ 1 đến 100");
        }
        if (((long) page + 1) * size > MAX_RESULT_WINDOW) {
            throw new IllegalArgumentException("Trang quá sâu; chỉ xem được " + MAX_RESULT_WINDOW + " kết quả đầu tiên");
        }
        return PageRequest.of(page, size, STABLE_ORDER);
    }

    public static String filterFingerprint(String destinationLocation, String priceRange, String departureDate) {
        return filterFingerprint(destinationLocation, priceRange, departureDate, null);
    }

    public static String filterFingerprint(String destinationLocation, String priceRange, String departureDate, String keyword) {
        String canonical = field(destinationLocation) + field(priceRange) + field(departureDate)
                + (keyword == null || keyword.isEmpty() ? "" : field(keyword));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String field(String value) {
        String safe = value == null ? "" : value;
        return safe.length() + ":" + safe;
    }

    private String prefix() {
        if (cacheDirty) invalidateCache();
        if (redisTemplate == null) return "sgu-tour:search:v2:0:";
        try {
            Object generation = redisTemplate.opsForValue().get(GENERATION_KEY);
            return "sgu-tour:search:v2:" + (generation instanceof Number ? generation : 0) + ":";
        } catch (DataAccessException unavailable) {
            return "sgu-tour:search:v2:0:";
        }
    }

    private Page<TourDocument> cached(String key, PageRequest page) {
        if (cacheDirty || redisTemplate == null) return null;
        try {
            Object value = redisTemplate.opsForValue().get(key);
            if (value instanceof CachedPage<?> stored && stored.getContent() != null
                    && stored.getPage() == page.getPageNumber() && stored.getSize() == page.getPageSize()
                    && stored.getTotal() >= 0 && stored.getContent().size() <= page.getPageSize()
                    && stored.getContent().stream().allMatch(TourDocument.class::isInstance)) {
                return new PageImpl<>(stored.getContent().stream().map(TourDocument.class::cast).toList(), page, stored.getTotal());
            }
        } catch (SerializationException | DataAccessException ignored) {
        }
        return null;
    }

    private void cache(String key, Page<TourDocument> result) {
        if (cacheDirty || redisTemplate == null) return;
        var value = new CachedPage<>(new ArrayList<>(result.getContent()), result.getNumber(), result.getSize(), result.getTotalElements());
        try {
            redisTemplate.opsForValue().set(key, value, 10, TimeUnit.MINUTES);
        } catch (SerializationException | DataAccessException ignored) {
        }
    }

    private static ResponseStatusException unavailable(DataAccessException ex) {
        log.warn("Search backend unavailable: {}", ex.getClass().getSimpleName());
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Dịch vụ tìm kiếm tạm thời không khả dụng; vui lòng thử lại", ex);
    }
}
