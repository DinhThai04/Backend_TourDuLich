package com.sgutour.catalog.tour.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sgutour.catalog.file.dto.response.TourFileResponse;
import com.sgutour.catalog.file.service.FileService;
import com.sgutour.catalog.tour.repository.TourRepository;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Keeps tour images available across HA replicas via Redis, with local snapshot file fallback.
 */
@Component
@Slf4j
public class TourImageCache {

    private static final TypeReference<Map<String, List<String>>> SNAPSHOT_TYPE = new TypeReference<>() {};
    private static final int MEDIA_BATCH_SIZE = 50;
    private static final String REDIS_IMAGES_KEY = "sgu-tour:images:v1";
    private static final String REDIS_VERSION_KEY = "sgu-tour:images:v1:version";

    private final FileService fileService;
    private final TourRepository tourRepository;
    private final ObjectMapper objectMapper;
    private final Path snapshotFile;
    private final RedisTemplate<String, Object> redisTemplate;

    private volatile Map<String, List<String>> imagesByTourId;
    private volatile long lastSyncedRedisVersion = -1L;
    private long generation;

    public TourImageCache(FileService fileService,
                          TourRepository tourRepository,
                          ObjectMapper objectMapper,
                          @Value("${app.tour-images.snapshot-file:data/tour-images.json}") String snapshotFile) {
        this(fileService, tourRepository, objectMapper, snapshotFile, null);
    }

    @Autowired
    public TourImageCache(FileService fileService,
                          TourRepository tourRepository,
                          ObjectMapper objectMapper,
                          @Value("${app.tour-images.snapshot-file:data/tour-images.json}") String snapshotFile,
                          @Autowired(required = false) RedisTemplate<String, Object> redisTemplate) {
        this.fileService = fileService;
        this.tourRepository = tourRepository;
        this.objectMapper = objectMapper;
        this.snapshotFile = Path.of(snapshotFile);
        this.redisTemplate = redisTemplate;
        this.imagesByTourId = readSnapshot();
    }

    public Map<String, List<String>> byTourId() {
        syncFromRedisIfNeeded();
        return imagesByTourId;
    }

    @Scheduled(initialDelayString = "${app.tour-images.refresh-delay-ms:5000}",
            fixedDelayString = "${app.tour-images.refresh-interval-ms:300000}")
    @SchedulerLock(name = "catalog_tour_image_cache_refresh", lockAtMostFor = "PT4M", lockAtLeastFor = "PT10S")
    public void refresh() {
        long generationBefore;
        synchronized (this) {
            generationBefore = generation;
        }
        Map<String, List<String>> loaded;
        try {
            loaded = load();
        } catch (RuntimeException failure) {
            log.warn("Cannot refresh tour images from file service; keeping {} cached tour(s): {}",
                    imagesByTourId.size(), failure.toString());
            return;
        }
        if (loaded == null) {
            log.warn("File service returned an incomplete tour image payload; keeping {} cached tour(s)",
                    imagesByTourId.size());
            return;
        }
        synchronized (this) {
            if (generation != generationBefore) {
                log.info("Tour images changed during refresh; discarding the older batch");
                return;
            }
            if (loaded.isEmpty() && !imagesByTourId.isEmpty()) {
                log.warn("File service returned no tour images; keeping {} cached tour(s)",
                        imagesByTourId.size());
                return;
            }
            imagesByTourId = loaded;
            writeSnapshot(loaded);
            writeRedis(loaded);
        }
    }

    public synchronized void update(String tourId, List<String> urls) {
        if (tourId == null || tourId.isBlank()) {
            return;
        }
        syncFromRedisIfNeeded();
        Map<String, List<String>> updated = new LinkedHashMap<>(imagesByTourId);
        if (urls == null || urls.isEmpty()) {
            updated.remove(tourId);
        } else {
            updated.put(tourId, List.copyOf(urls));
        }
        generation++;
        imagesByTourId = updated;
        writeSnapshot(updated);
        writeRedis(updated);
    }

    @SuppressWarnings("unchecked")
    private void syncFromRedisIfNeeded() {
        if (redisTemplate == null) return;
        try {
            Object rawVersion = redisTemplate.opsForValue().get(REDIS_VERSION_KEY);
            long version = rawVersion instanceof Number n ? n.longValue() : -1L;
            if (version > 0 && version != lastSyncedRedisVersion) {
                Object rawMap = redisTemplate.opsForValue().get(REDIS_IMAGES_KEY);
                if (rawMap instanceof Map<?, ?> map) {
                    Map<String, List<String>> parsed = new LinkedHashMap<>();
                    for (var entry : map.entrySet()) {
                        if (entry.getKey() != null && entry.getValue() instanceof List<?> list) {
                            parsed.put(String.valueOf(entry.getKey()),
                                    list.stream().filter(Objects::nonNull).map(String::valueOf).toList());
                        }
                    }
                    imagesByTourId = parsed;
                    lastSyncedRedisVersion = version;
                }
            }
        } catch (RuntimeException unavailable) {
            // Redis optional fallback: serve local memory/disk snapshot.
        }
    }

    private void writeRedis(Map<String, List<String>> images) {
        if (redisTemplate == null) return;
        try {
            redisTemplate.opsForValue().set(REDIS_IMAGES_KEY, new LinkedHashMap<>(images));
            Long nextVersion = redisTemplate.opsForValue().increment(REDIS_VERSION_KEY);
            if (nextVersion != null) {
                lastSyncedRedisVersion = nextVersion;
            }
        } catch (RuntimeException unavailable) {
            log.debug("Redis unavailable for tour image sync; local snapshot remains active");
        }
    }

    private Map<String, List<String>> load() {
        List<String> tourIds = tourRepository.findAllIds().stream().map(String::valueOf).toList();
        List<TourFileResponse> files = new ArrayList<>();
        for (int start = 0; start < tourIds.size(); start += MEDIA_BATCH_SIZE) {
            List<String> batchIds = tourIds.subList(start, Math.min(start + MEDIA_BATCH_SIZE, tourIds.size()));
            List<TourFileResponse> batch = fileService.getTourMedia(batchIds);
            if (batch == null || (batch.isEmpty() && batchIds.stream().anyMatch(imagesByTourId::containsKey))) {
                return null;
            }
            files.addAll(batch);
        }
        if (files.isEmpty()) {
            return Map.of();
        }
        return files.stream()
                .filter(Objects::nonNull)
                .filter(file -> file.getTourId() != null && !file.getTourId().isBlank())
                .filter(file -> file.getUrl() != null && !file.getUrl().isBlank())
                .collect(Collectors.groupingBy(
                        TourFileResponse::getTourId,
                        Collectors.mapping(TourFileResponse::getUrl, Collectors.toList())));
    }

    private Map<String, List<String>> readSnapshot() {
        if (!Files.isRegularFile(snapshotFile)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(snapshotFile.toFile(), SNAPSHOT_TYPE);
        } catch (IOException | RuntimeException failure) {
            log.warn("Cannot read tour image snapshot {}: {}", snapshotFile, failure.toString());
            return Map.of();
        }
    }

    private void writeSnapshot(Map<String, List<String>> images) {
        Path temporary = null;
        try {
            Path directory = snapshotFile.toAbsolutePath().getParent();
            Files.createDirectories(directory);
            temporary = Files.createTempFile(directory, "tour-images", ".json");
            objectMapper.writeValue(temporary.toFile(), images);
            Files.move(temporary, snapshotFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            log.warn("Cannot persist tour image snapshot {}: {}", snapshotFile, failure.toString());
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException | SecurityException failure) {
                    log.warn("Cannot remove temporary tour image snapshot: {}", failure.getClass().getSimpleName());
                }
            }
        }
    }
}
