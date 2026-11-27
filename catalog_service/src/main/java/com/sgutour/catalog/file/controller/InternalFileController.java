package com.sgutour.catalog.file.controller;

import com.sgutour.catalog.file.dto.internal.LockAvatarRequest;
import com.sgutour.catalog.file.dto.internal.LockAvatarResponse;
import com.sgutour.catalog.file.dto.internal.VerifyFileResponse;
import com.sgutour.catalog.file.entity.FileMgmt;
import com.sgutour.catalog.file.entity.FileReference;
import com.sgutour.catalog.file.repository.FileMgmtRepository;
import com.sgutour.catalog.file.repository.FileReferenceRepository;
import com.sgutour.catalog.file.service.FileService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/internal/file/files")
@RequiredArgsConstructor
public class InternalFileController {

    private final FileService fileService;
    private final FileMgmtRepository fileMgmtRepository;
    private final FileReferenceRepository fileReferenceRepository;

    @PostMapping("/lock-avatar/{ownerId}")
    public ResponseEntity<LockAvatarResponse> lockAvatar(
            @PathVariable String ownerId,
            @Valid @RequestBody LockAvatarRequest request) {
        LockAvatarResponse response = fileService.lockAvatar(ownerId, request.getFileId().toString());
        return ResponseEntity.created(URI.create("/file/internal/file/files/lock-avatar/" + ownerId))
                .body(response);
    }

    @GetMapping("/{fileId}/verify")
    public ResponseEntity<VerifyFileResponse> verifyFile(@PathVariable String fileId) {
        UUID parsedUuid;
        try {
            parsedUuid = UUID.fromString(fileId);
        } catch (IllegalArgumentException invalid) {
            return ResponseEntity.badRequest().build();
        }
        Optional<FileMgmt> fileOpt = fileMgmtRepository.findById(fileId);
        if (fileOpt.isEmpty()) {
            return ResponseEntity.ok(VerifyFileResponse.builder()
                    .fileId(parsedUuid)
                    .exists(false)
                    .build());
        }

        FileMgmt fileMgmt = fileOpt.get();
        List<FileReference> references = fileReferenceRepository.findByFileId(fileId);

        String ownerType = "UNKNOWN";
        String ownerId = "";
        boolean canDelete = false;

        if (!references.isEmpty()) {
            FileReference ref = references.get(0);
            ownerType = ref.getOwnerType();
            ownerId = ref.getOwnerId();
            canDelete = "AVATAR".equals(ownerType) || "TOUR".equals(ownerType);
        } else if (fileMgmt.getAvatarOwnerId() != null) {
            ownerType = "AVATAR";
            ownerId = fileMgmt.getAvatarOwnerId();
            canDelete = true;
        } else if (!"null".equals(fileMgmt.getTourId())) {
            ownerType = "TOUR";
            ownerId = fileMgmt.getTourId();
            canDelete = true;
        }

        VerifyFileResponse response = VerifyFileResponse.builder()
                .fileId(UUID.fromString(fileId))
                .exists(true)
                .ownerType(ownerType)
                .ownerId(ownerId)
                .url(fileMgmt.getUrl())
                .canDelete(canDelete)
                .build();

        return ResponseEntity.ok(response);
    }

    @DeleteMapping("/cleanup-refs/{ownerId}")
    public ResponseEntity<Void> cleanupRefs(@PathVariable String ownerId) {
        fileService.cleanupReferences(ownerId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/detach-tour-gallery/{tourId}")
    public ResponseEntity<Void> detachTourGallery(@PathVariable String tourId,
                                                  @RequestHeader("X-Event-Id") String eventId) {
        fileService.detachTourGallery(tourId, eventId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/detach-account-media/{ownerId}")
    public ResponseEntity<Void> detachAccountMedia(@PathVariable String ownerId,
                                                     @RequestHeader("X-Event-Id") String eventId) {
        fileService.detachAccountMedia(ownerId, eventId);
        return ResponseEntity.noContent().build();
    }
}
