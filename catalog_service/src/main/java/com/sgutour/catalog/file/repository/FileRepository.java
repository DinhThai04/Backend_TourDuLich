package com.sgutour.catalog.file.repository;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.sgutour.catalog.common.util.ImageUploadPolicy;
import com.sgutour.catalog.file.dto.FileInfo;
import com.sgutour.catalog.file.entity.FileMgmt;
import com.sgutour.catalog.file.exception.MediaStorageException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Repository;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Repository
@RequiredArgsConstructor
public class FileRepository {

    private final Cloudinary cloudinary;

    public FileInfo store(MultipartFile file) throws IOException {
        ImageUploadPolicy.validate(List.of(file));
        byte[] bytes = file.getBytes();
        Map<?, ?> uploadResult;
        try {
            uploadResult = cloudinary.uploader().upload(bytes, ObjectUtils.asMap(
                    "public_id", UUID.randomUUID().toString(),
                    "resource_type", "image"
            ));
        } catch (RuntimeException upstreamFailure) {
            throw new MediaStorageException("Chưa tải được ảnh lên Cloudinary", upstreamFailure);
        }

        return FileInfo.builder()
                .name(Objects.toString(uploadResult.get("original_filename"), "unknown"))
                .size(file.getSize())
                .contentType(file.getContentType())
                .path(Objects.toString(uploadResult.get("public_id"), ""))
                .url(Objects.toString(uploadResult.get("secure_url"), ""))
                .build();
    }

    public Resource read(FileMgmt fileMgmt) throws IOException {
        byte[] data = new CloudinaryImageReader().read(fileMgmt.getUrl(), cloudinary.config.cloudName);
        return new ByteArrayResource(data);
    }

    public void delete(FileMgmt fileMgmt) {
        if (!canDelete(fileMgmt)) {
            throw new IllegalArgumentException("Chưa xác minh được public_id của ảnh trong tài khoản Cloudinary này; cần kiểm tra thủ công");
        }
        try {
            Map<?, ?> result = cloudinary.uploader().destroy(fileMgmt.getPath(), ObjectUtils.asMap("resource_type", "image", "invalidate", true));
            if (!Set.of("ok", "not found").contains(Objects.toString(result.get("result"), ""))) {
                throw new MediaStorageException("Cloudinary chưa xác nhận xóa ảnh; dữ liệu ảnh được giữ lại để thử lại");
            }
        } catch (IOException e) {
            throw new MediaStorageException("Chưa xóa được ảnh trên Cloudinary; dữ liệu ảnh được giữ lại để thử lại", e);
        }
    }

    public boolean canDelete(FileMgmt file) {
        if (file.getPath() == null || file.getPath().isBlank() || file.getUrl() == null) {
            return false;
        }
        try {
            var uri = URI.create(file.getUrl());
            String expected = "/" + Pattern.quote(cloudinary.config.cloudName) + "/image/upload/v[0-9]+/"
                    + Pattern.quote(file.getPath()) + "\\.[A-Za-z0-9]+";
            return "https".equals(uri.getScheme()) && "res.cloudinary.com".equals(uri.getHost())
                    && uri.getRawPath().matches(expected) && uri.getUserInfo() == null && uri.getPort() == -1;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
