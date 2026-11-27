package com.sgutour.catalog.file.service;

import com.sgutour.catalog.common.exception.AppException;
import com.sgutour.catalog.common.exception.ErrorCode;
import com.sgutour.catalog.common.util.ImageUploadPolicy;
import com.sgutour.catalog.file.dto.FileInfo;
import com.sgutour.catalog.file.dto.internal.LockAvatarResponse;
import com.sgutour.catalog.file.dto.response.FileData;
import com.sgutour.catalog.file.dto.response.FileOwnerResponse;
import com.sgutour.catalog.file.dto.response.FileResponse;
import com.sgutour.catalog.file.dto.response.TourFileResponse;
import com.sgutour.catalog.file.entity.FileMgmt;
import com.sgutour.catalog.file.entity.FileReference;
import com.sgutour.catalog.file.mapper.FileMgmtMapper;
import com.sgutour.catalog.file.repository.FileMgmtRepository;
import com.sgutour.catalog.file.repository.FileReferenceRepository;
import com.sgutour.catalog.file.repository.FileRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.experimental.FieldDefaults;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE, makeFinal = true)
public class FileService implements AdviceMediaLookup {
    private static final String DETACHED_TOUR_ID = "null";
    private static final String UNASSIGNED_OWNER = "";
    private static final long MAX_DETACHED_IMAGES = 500;

    FileRepository fileRepository;
    FileMgmtRepository fileMgmtRepository;
    FileReferenceRepository fileReferenceRepository;
    FileMgmtMapper fileMgmtMapper;
    JdbcTemplate jdbc;
    TransactionTemplate transactions;
    AvatarWritePolicy avatarAccess;

    public FileResponse uploadFile(MultipartFile file, Integer locationId) throws IOException {
        if (locationId != null && locationId < 1) {
            throw new IllegalArgumentException("ID địa điểm không hợp lệ");
        }
        requireDetachedQuota();
        ImageUploadPolicy.validate(List.of(file));

        var fileInfo = fileRepository.store(file);
        var fileMgmt = fileMgmtMapper.toFileMgmt(fileInfo);
        fileMgmt.setId(UUID.randomUUID().toString());
        fileMgmt.setOwnerId(UNASSIGNED_OWNER);
        fileMgmt.setTourId(DETACHED_TOUR_ID);
        fileMgmt.setLocationId(locationId);

        var completion = new AtomicReference<Integer>();
        boolean linked = false;
        try {
            transactions.executeWithoutResult(status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int code) {
                        completion.set(code);
                    }
                });
                detachPreviousLocationImages(locationId);
                var storedFile = fileMgmtRepository.saveAndFlush(fileMgmt);
                if (locationId != null) {
                    addReference(storedFile, "LOCATION", Integer.toString(locationId));
                }
            });
            linked = true;
        } catch (DataIntegrityViolationException concurrentEdit) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Ảnh địa điểm đang được cập nhật ở nơi khác; hãy tải lại rồi thử lại", concurrentEdit);
        } finally {
            if (!linked && completion.get() == null) {
                completion.set(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            cleanupUncommitted(completion.get(), List.of(fileMgmt), List.of(), "Location image");
        }
        return FileResponse.builder()
                .originalFileName(file.getOriginalFilename())
                .url(fileInfo.getUrl())
                .build();
    }

    private void detachPreviousLocationImages(Integer locationId) {
        if (locationId == null) return;
        var previous = fileMgmtRepository.findByLocationId(locationId);
        for (var image : previous) {
            image.setLocationId(null);
            removeReference(image, "LOCATION", Integer.toString(locationId));
        }
        if (!previous.isEmpty()) {
            fileMgmtRepository.saveAll(previous);
            fileMgmtRepository.flush();
        }
    }

    private void requireDetachedQuota() {
        if (fileMgmtRepository.countByTourIdAndOwnerIdAndLocationIdIsNullAndAvatarOwnerIdIsNull(
                DETACHED_TOUR_ID, UNASSIGNED_OWNER) >= MAX_DETACHED_IMAGES) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Đã có quá nhiều ảnh chờ dọn; hãy xóa ảnh mồ côi trước khi tải thêm");
        }
    }

    public FileData download(String fileId) throws IOException {
        var fileMgmt = fileMgmtRepository.findById(fileId)
                .orElseThrow(() -> new AppException(ErrorCode.FILE_NOT_FOUND));
        var resource = fileRepository.read(fileMgmt);
        return new FileData(fileMgmt.getContentType(), resource);
    }

    public FileOwnerResponse getFileByOwnerId(String ownerId) {
        FileMgmt avatar = fileMgmtRepository.findByAvatarOwnerId(ownerId)
                .orElseThrow(() -> new AppException(ErrorCode.FILE_NOT_FOUND));
        return new FileOwnerResponse(avatar.getUrl(), avatar.getContentType(), avatar.getSize());
    }

    @Override
    public List<TourFileResponse> media(List<String> tourIds) {
        return getTourMedia(tourIds);
    }

    public List<TourFileResponse> getTourMedia(List<String> tourIds) {
        if (tourIds == null || tourIds.isEmpty() || tourIds.size() > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cần từ 1 đến 50 ID tour");
        }
        Set<String> normalized = new TreeSet<>();
        for (String id : tourIds) {
            try {
                if (id == null || !id.matches("[0-9]{1,10}") || Integer.parseInt(id) <= 0) {
                    throw new IllegalArgumentException();
                }
                normalized.add(String.valueOf(Integer.parseInt(id)));
            } catch (IllegalArgumentException invalid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ID tour không hợp lệ");
            }
        }
        return fileMgmtRepository.findByTourIdInOrderByIdAsc(List.copyOf(normalized)).stream()
                .map(file -> new TourFileResponse(file.getTourId(), file.getUrl()))
                .toList();
    }

    public List<FileResponse> uploadImageTour(String tourId, List<MultipartFile> files) throws IOException {
        return editTourImages(tourId, List.of(), files).stream()
                .map(image -> FileResponse.builder().url(image.getUrl()).build())
                .toList();
    }

    public FileResponse uploadAvt(String ownerId, MultipartFile file) throws IOException {
        try {
            if (ownerId == null || !ownerId.matches("[1-9][0-9]{0,18}") || Long.parseLong(ownerId) < 1) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("ID tài khoản không hợp lệ");
        }
        avatarAccess.requireWritable(ownerId, false);
        ImageUploadPolicy.validateAvatar(file);
        requireDetachedQuota();

        var fileInfo = fileRepository.store(file);
        var fileMgmt = avatarRecord(ownerId, fileInfo);

        var completion = new AtomicReference<Integer>();
        var avatarVersion = new AtomicReference<Long>();
        boolean stored = false;
        try {
            transactions.executeWithoutResult(status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int code) {
                        completion.set(code);
                    }
                });
                lockWritableAvatar(ownerId);
                avatarAccess.requireWritable(ownerId, true);
                jdbc.update("UPDATE avatar_media_lock SET avatar_version=avatar_version+1 WHERE owner_id=?", ownerId);
                avatarVersion.set(jdbc.queryForObject(
                        "SELECT avatar_version FROM avatar_media_lock WHERE owner_id=?", Long.class, ownerId));
                var previous = fileMgmtRepository.findByAvatarOwnerId(ownerId);
                previous.ifPresent(old -> {
                    old.setAvatarOwnerId(null);
                    old.setOwnerId(UNASSIGNED_OWNER);
                    old.setTourId(DETACHED_TOUR_ID);
                    fileMgmtRepository.save(old);
                    removeReference(old, "AVATAR", ownerId);
                });
                fileMgmtRepository.flush();
                var storedFile = fileMgmtRepository.saveAndFlush(fileMgmt);
                addReference(storedFile, "AVATAR", ownerId);
            });
            stored = true;
        } finally {
            if (!stored && completion.get() == null) {
                completion.set(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            cleanupUncommitted(completion.get(), List.of(fileMgmt), List.of(), "Avatar");
        }
        return FileResponse.builder()
                .originalFileName(file.getOriginalFilename())
                .url(fileInfo.getUrl())
                .avatarVersion(avatarVersion.get())
                .build();
    }

    private FileMgmt avatarRecord(String ownerId, FileInfo fileInfo) {
        var fileMgmt = fileMgmtMapper.toFileMgmt(fileInfo);
        fileMgmt.setId(UUID.randomUUID().toString());
        fileMgmt.setOwnerId(ownerId);
        fileMgmt.setTourId(DETACHED_TOUR_ID);
        fileMgmt.setAvatarOwnerId(ownerId);
        return fileMgmt;
    }

    private void lockAvatar(String ownerId) {
        jdbc.update("INSERT INTO avatar_media_lock(owner_id) VALUES (?) ON DUPLICATE KEY UPDATE owner_id=owner_id", ownerId);
        jdbc.queryForObject("SELECT owner_id FROM avatar_media_lock WHERE owner_id=? FOR UPDATE", String.class, ownerId);
    }

    private void lockWritableAvatar(String ownerId) {
        lockAvatar(ownerId);
        LocalDateTime deletedAt = jdbc.queryForObject(
                "SELECT deleted_at FROM avatar_media_lock WHERE owner_id=? FOR UPDATE",
                LocalDateTime.class, ownerId);
        if (deletedAt != null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tài khoản");
        }
    }

    @Transactional
    public LockAvatarResponse lockAvatar(String ownerId, String fileId) {
        requireValidOwnerId(ownerId);
        UUID parsedFileId;
        try {
            parsedFileId = UUID.fromString(fileId);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("ID file không hợp lệ");
        }
        lockWritableAvatar(ownerId);
        var existing = fileMgmtRepository.findByAvatarOwnerId(ownerId);
        if (existing.isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Avatar đã được gán cho tài khoản");
        }
        var file = fileMgmtRepository.lockById(parsedFileId.toString())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy file"));
        if (file.getAvatarOwnerId() != null || file.getLocationId() != null
                || !DETACHED_TOUR_ID.equals(file.getTourId()) || !UNASSIGNED_OWNER.equals(file.getOwnerId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "File không còn ở trạng thái chờ gán");
        }
        jdbc.update("UPDATE avatar_media_lock SET avatar_version=avatar_version+1 WHERE owner_id=?", ownerId);
        Long avatarVersion = jdbc.queryForObject(
                "SELECT avatar_version FROM avatar_media_lock WHERE owner_id=?", Long.class, ownerId);
        file.setAvatarOwnerId(ownerId);
        file.setOwnerId(ownerId);
        var saved = fileMgmtRepository.saveAndFlush(file);
        addReference(saved, "AVATAR", ownerId);
        return LockAvatarResponse.builder()
                .fileId(parsedFileId)
                .avatarOwnerId(ownerId)
                .url(saved.getUrl())
                .avatarVersion(avatarVersion)
                .locked(true)
                .build();
    }

    @Transactional
    public void cleanupReferences(String ownerId) {
        requireValidOwnerId(ownerId);
        lockAvatar(ownerId);
        markAccountMediaDeleted(ownerId);
    }

    @Transactional
    public void detachAccountMedia(String ownerId, String eventId) {
        requireValidOwnerId(ownerId);
        UUID eventUuid;
        try {
            eventUuid = UUID.fromString(eventId);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("ID sự kiện không hợp lệ");
        }
        int accepted = jdbc.update("""
                INSERT IGNORE INTO file_inbox(consumer,event_id,event_type,received_at)
                VALUES ('file.account.media.detach.v1',?,'auth.account.deleted.v1',CURRENT_TIMESTAMP(6))
                """, eventUuid.toString());
        if (accepted == 0) return;

        lockAvatar(ownerId);
        markAccountMediaDeleted(ownerId);
        jdbc.update("""
                UPDATE file_inbox SET processed_at=CURRENT_TIMESTAMP(6)
                WHERE consumer='file.account.media.detach.v1' AND event_id=?
                """, eventUuid.toString());
    }

    private void markAccountMediaDeleted(String ownerId) {
        jdbc.update("UPDATE avatar_media_lock SET deleted_at=COALESCE(deleted_at,CURRENT_TIMESTAMP(6)) WHERE owner_id=?", ownerId);
        jdbc.update("""
                UPDATE file_mgmt
                SET avatar_owner_id=NULL, owner_id='', tour_id='null'
                WHERE avatar_owner_id=? OR (owner_id=? AND (tour_id IS NULL OR tour_id='null') AND location_id IS NULL)
                """, ownerId, ownerId);
        jdbc.update("DELETE FROM file_reference WHERE owner_type='AVATAR' AND owner_id=?", ownerId);
    }

    private static void requireValidOwnerId(String ownerId) {
        try {
            if (ownerId == null || !ownerId.matches("[1-9][0-9]{0,18}") || Long.parseLong(ownerId) < 1) {
                throw new IllegalArgumentException();
            }
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("ID tài khoản không hợp lệ");
        }
    }

    private void cleanupUncommitted(Integer completion, List<FileMgmt> uploaded, List<FileMgmt> superseded, String subject) {
        if (completion == null) return;
        if (completion == TransactionSynchronization.STATUS_ROLLED_BACK) {
            deleteUploaded(uploaded);
            deleteUploaded(superseded);
        } else if (completion == TransactionSynchronization.STATUS_UNKNOWN) {
            log.warn("{} commit outcome unknown; verify {} asset(s) before cleanup", subject, uploaded.size() + superseded.size());
        }
    }

    public List<TourFileResponse> editTourImages(String tourId, List<String> removedUrls, List<MultipartFile> uploads) throws IOException {
        if (!isTourId(tourId)) {
            throw new IllegalArgumentException("ID tour không hợp lệ");
        }
        var remove = removedUrls == null ? List.<String>of() : removedUrls;
        var files = uploads == null ? List.<MultipartFile>of() : uploads;
        if (remove.size() > 50 || remove.stream().anyMatch(url -> url == null || url.isBlank() || url.length() > 2048)) {
            throw new IllegalArgumentException("Danh sách ảnh không hợp lệ");
        }
        ImageUploadPolicy.validate(files);
        requireWritableTourMedia(tourId);

        var unique = new HashSet<>(remove);
        var previous = unique.isEmpty() ? List.<FileMgmt>of() : fileMgmtRepository.findByTourIdAndUrlIn(tourId, List.copyOf(unique));
        var found = previous.stream().map(FileMgmt::getUrl).collect(Collectors.toSet());
        if (!found.equals(unique)) {
            throw new IllegalArgumentException("Ảnh đã thay đổi hoặc không thuộc tour đang sửa");
        }
        var current = fileMgmtRepository.findByTourId(tourId);
        var existingFingerprints = current.stream()
                .filter(image -> !unique.contains(image.getUrl()))
                .map(FileMgmt::getMd5Checksum)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        var pending = new LinkedHashMap<String, MultipartFile>();
        for (var upload : files) {
            String fingerprint = fingerprint(upload);
            if (!existingFingerprints.contains(fingerprint)) {
                pending.putIfAbsent(fingerprint, upload);
            }
        }
        if (!pending.isEmpty() && current.size() - previous.size() + pending.size() > ImageUploadPolicy.MAX_IMAGES) {
            throw new IllegalArgumentException("Mỗi tour tối đa 10 ảnh; hãy gỡ bớt ảnh trước khi thêm");
        }
        if (!pending.isEmpty()) {
            requireDetachedQuota();
        }

        var uploaded = new ArrayList<FileMgmt>();
        var superseded = new ArrayList<FileMgmt>();
        var completion = new AtomicReference<Integer>();
        boolean committedBlock = false;
        List<TourFileResponse> linked;
        try {
            for (var entry : pending.entrySet()) {
                var upload = entry.getValue();
                if (upload == null || upload.isEmpty()) {
                    throw new IllegalArgumentException("File ảnh trống");
                }
                var info = fileRepository.store(upload);
                var record = fileMgmtMapper.toFileMgmt(info);
                record.setId(UUID.randomUUID().toString());
                record.setOwnerId(UNASSIGNED_OWNER);
                record.setTourId(tourId);
                record.setMd5Checksum(entry.getKey());
                uploaded.add(record);
            }
            linked = transactions.execute(status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int code) {
                        completion.set(code);
                    }
                });
                return linkTourImages(tourId, unique, previous, current, uploaded, superseded);
            });
            committedBlock = true;
        } finally {
            if (!committedBlock && completion.get() == null) {
                completion.set(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            cleanupUncommitted(completion.get(), uploaded, superseded, "Tour image");
        }
        deleteUploaded(superseded);
        return linked;
    }

    private List<TourFileResponse> linkTourImages(String tourId, Set<String> removedUrls,
                                                  List<FileMgmt> previous, List<FileMgmt> current,
                                                  List<FileMgmt> uploaded, List<FileMgmt> superseded) {
        lockWritableTourMedia(tourId);
        var locked = fileMgmtRepository.findByTourId(tourId);
        if (locked.size() != current.size() || !urls(locked).equals(urls(current))) {
            throw new IllegalArgumentException("Ảnh đã thay đổi, vui lòng tải lại");
        }
        if (locked.size() - previous.size() + uploaded.size() > ImageUploadPolicy.MAX_IMAGES) {
            throw new IllegalArgumentException("Mỗi tour tối đa 10 ảnh; hãy gỡ bớt ảnh trước khi thêm");
        }
        var lockedFingerprints = locked.stream()
                .filter(image -> !removedUrls.contains(image.getUrl()))
                .map(FileMgmt::getMd5Checksum)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        for (var iterator = uploaded.iterator(); iterator.hasNext(); ) {
            var record = iterator.next();
            if (lockedFingerprints.contains(record.getMd5Checksum())) {
                superseded.add(record);
                iterator.remove();
            }
        }
        var storedUploads = fileMgmtRepository.saveAll(uploaded);
        previous.forEach(image -> removeReference(image, "TOUR", tourId));
        for (var old : previous) {
            old.setTourId(DETACHED_TOUR_ID);
            old.setOwnerId(UNASSIGNED_OWNER);
        }
        fileMgmtRepository.saveAll(previous);
        fileMgmtRepository.flush();
        var retained = new ArrayList<FileMgmt>();
        locked.stream().filter(image -> !removedUrls.contains(image.getUrl())).forEach(retained::add);
        retained.addAll(storedUploads);
        retained.forEach(image -> addReference(image, "TOUR", tourId));
        return getTourMedia(List.of(tourId));
    }

    private void addReference(FileMgmt file, String ownerType, String ownerId) {
        if (file.getId() == null || fileReferenceRepository.existsByFileIdAndOwnerTypeAndOwnerId(
                file.getId(), ownerType, ownerId)) {
            return;
        }
        fileReferenceRepository.save(FileReference.builder()
                .fileId(file.getId())
                .ownerType(ownerType)
                .ownerId(ownerId)
                .createdAt(LocalDateTime.now())
                .build());
    }

    private void removeReference(FileMgmt file, String ownerType, String ownerId) {
        if (file.getId() != null) {
            fileReferenceRepository.deleteByFileIdAndOwnerTypeAndOwnerId(file.getId(), ownerType, ownerId);
        }
    }

    private void requireWritableTourMedia(String tourId) {
        var deletionTimes = jdbc.query("SELECT deleted_at FROM tour_media_lock WHERE tour_id=?",
                (result, row) -> result.getTimestamp("deleted_at"), tourId);
        if (!deletionTimes.isEmpty() && deletionTimes.getFirst() != null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tour");
        }
    }

    private void lockWritableTourMedia(String tourId) {
        lockOrCreateTourMedia(tourId);
        LocalDateTime deletedAt = jdbc.queryForObject(
                "SELECT deleted_at FROM tour_media_lock WHERE tour_id=? FOR UPDATE",
                LocalDateTime.class, tourId);
        if (deletedAt != null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy tour");
        }
    }

    private void lockOrCreateTourMedia(String tourId) {
        jdbc.update("INSERT INTO tour_media_lock(tour_id) VALUES (?) ON DUPLICATE KEY UPDATE tour_id=tour_id", tourId);
        jdbc.queryForObject("SELECT tour_id FROM tour_media_lock WHERE tour_id=? FOR UPDATE", String.class, tourId);
    }

    private static String fingerprint(MultipartFile upload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(upload.getBytes()));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("Không đọc được file ảnh", unreadable);
        }
    }

    private static Set<String> urls(List<FileMgmt> images) {
        return images.stream().map(FileMgmt::getUrl).collect(Collectors.toSet());
    }

    private void deleteQuietly(FileMgmt image) {
        try {
            fileRepository.delete(image);
        } catch (RuntimeException cleanupFailed) {
            log.warn("Cloudinary cleanup required for public_id={}", image.getPath());
        }
    }

    private void deleteUploaded(List<FileMgmt> images) {
        for (var image : images) {
            deleteQuietly(image);
        }
    }

    private boolean isTourId(String id) {
        return id != null && id.matches("[1-9][0-9]{0,8}");
    }

    public Page<DetachedImage> detachedImages(int page) {
        if (page < 0 || page > 100000) {
            throw new IllegalArgumentException("Trang không hợp lệ");
        }
        return fileMgmtRepository.findByTourIdAndOwnerIdAndLocationIdIsNullAndAvatarOwnerIdIsNull(
                        DETACHED_TOUR_ID, UNASSIGNED_OWNER, PageRequest.of(page, 15, Sort.by("id")))
                .map(image -> new DetachedImage(image.getId(), image.getUrl(), image.getPath(), fileRepository.canDelete(image)));
    }

    @Transactional
    public void detachTourGallery(String tourId) {
        if (!isTourId(tourId)) {
            throw new IllegalArgumentException("Invalid tour ID");
        }
        detachTourGalleryData(tourId);
    }

    @Transactional
    public void detachTourGallery(String tourId, String eventId) {
        if (!isTourId(tourId)) {
            throw new IllegalArgumentException("Invalid tour ID");
        }
        UUID eventUuid;
        try {
            eventUuid = UUID.fromString(eventId);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid event ID");
        }
        int accepted = jdbc.update("""
                INSERT IGNORE INTO file_inbox(consumer,event_id,event_type,received_at)
                VALUES ('file.tour.gallery.detach.v1',?,'tour.gallery.detach.requested.v1',CURRENT_TIMESTAMP(6))
                """, eventUuid.toString());
        if (accepted == 0) return;
        detachTourGalleryData(tourId);
        jdbc.update("""
                UPDATE file_inbox SET processed_at=CURRENT_TIMESTAMP(6)
                WHERE consumer='file.tour.gallery.detach.v1' AND event_id=?
                """, eventUuid.toString());
    }

    private void detachTourGalleryData(String tourId) {
        lockOrCreateTourMedia(tourId);
        jdbc.update("UPDATE tour_media_lock SET deleted_at=COALESCE(deleted_at,CURRENT_TIMESTAMP(6)) WHERE tour_id=?", tourId);
        var gallery = fileMgmtRepository.findByTourId(tourId);
        for (var image : gallery) {
            image.setTourId(DETACHED_TOUR_ID);
            image.setOwnerId(UNASSIGNED_OWNER);
        }
        fileMgmtRepository.saveAllAndFlush(gallery);
        jdbc.update("DELETE FROM file_reference WHERE owner_type = 'TOUR' AND owner_id = ?", tourId);
    }

    public record DetachedImage(String id, String url, String publicId, boolean verified) {}

    public void permanentlyDeleteDetachedImage(String id) {
        transactions.executeWithoutResult(status -> {
            var locked = fileMgmtRepository.lockById(id)
                    .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy ảnh; hãy tải lại danh sách"));
            if (!DETACHED_TOUR_ID.equals(locked.getTourId()) || !UNASSIGNED_OWNER.equals(locked.getOwnerId())
                    || locked.getLocationId() != null || locked.getAvatarOwnerId() != null) {
                throw new IllegalArgumentException("Phải gỡ ảnh khỏi tour trước khi xóa vĩnh viễn");
            }
            if (!fileRepository.canDelete(locked)) {
                throw new IllegalArgumentException("Ảnh cũ chưa xác minh được public_id; hãy kiểm tra trực tiếp trên Cloudinary");
            }
            var references = fileMgmtRepository.lockAssetReferences(locked.getPath(), locked.getUrl());
            if (references.stream().anyMatch(reference -> !DETACHED_TOUR_ID.equals(reference.getTourId())
                    || !UNASSIGNED_OWNER.equals(reference.getOwnerId())
                    || reference.getLocationId() != null
                    || reference.getAvatarOwnerId() != null)
                    || fileReferenceRepository.countReferencesForAssetUrl(locked.getUrl()) > 0) {
                throw new IllegalArgumentException("Ảnh còn được tham chiếu ở nơi khác; chưa thể xóa Cloudinary");
            }
            try {
                fileRepository.delete(locked);
            } catch (RuntimeException failed) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "Chưa xóa được ảnh trên Cloudinary; ảnh vẫn trong danh sách để thử lại", failed);
            }
            fileMgmtRepository.deleteAll(references.isEmpty() ? List.of(locked) : references);
            fileMgmtRepository.flush();
        });
    }
}
