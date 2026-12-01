package com.sgutour.catalog.file;

import com.sgutour.catalog.common.config.CatalogInternalSecurityProperties;
import com.sgutour.catalog.common.config.CatalogSecurityConfig;
import com.sgutour.catalog.common.config.CatalogWebConfig;
import com.sgutour.catalog.common.config.CustomJwtDecoder;
import com.sgutour.catalog.common.config.InternalCatalogAuthFilter;
import com.sgutour.catalog.file.config.DownloadThrottle;
import com.sgutour.catalog.file.config.TourGalleryAuthorization;
import com.sgutour.catalog.file.controller.FileController;
import com.sgutour.catalog.file.controller.InternalFileController;
import com.sgutour.catalog.file.dto.response.FileData;
import com.sgutour.catalog.file.dto.response.TourFileResponse;
import com.sgutour.catalog.file.repository.FileMgmtRepository;
import com.sgutour.catalog.file.repository.FileReferenceRepository;
import com.sgutour.catalog.file.service.FileService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {FileController.class, InternalFileController.class})
@Import({CatalogWebConfig.class, CatalogSecurityConfig.class, InternalCatalogAuthFilter.class,
        CatalogInternalSecurityProperties.class})
class MediaAccessTest {

    @Autowired
    MockMvc mvc;

    @MockBean
    FileService fileService;

    @MockBean
    TourGalleryAuthorization galleryAuthorization;

    @MockBean
    DownloadThrottle downloadThrottle;

    @MockBean
    FileMgmtRepository fileMgmtRepository;

    @MockBean
    FileReferenceRepository fileReferenceRepository;

    @MockBean
    CustomJwtDecoder decoder;

    @Test
    void publicTourReadsAndDownloadRemainAccessible() throws Exception {
        when(fileService.getTourMedia(List.of("1"))).thenReturn(List.of());
        when(downloadThrottle.reserve(any())).thenReturn(0L);
        when(fileService.download("abc")).thenReturn(new FileData("image/webp", new ByteArrayResource(new byte[]{1})));

        mvc.perform(get("/file/media/tours").param("tourIds","1")).andExpect(status().isOk());
        mvc.perform(get("/file/media/download/abc")).andExpect(status().isOk());
    }

    @Test
    void avatarUploadRequiresSameOwnerAndCustomerCannotEditTourGallery() throws Exception {
        var file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1});

        mvc.perform(multipart("/file/media/uploadAvt/99").file(file))
                .andExpect(status().isUnauthorized());

        mvc.perform(multipart("/file/media/uploadAvt/99").file(file)
                        .with(jwt().jwt(j -> j.subject("42"))))
                .andExpect(status().isForbidden());

        var changes = new MockMultipartFile("changes", "", "application/json", "[]".getBytes());
        mvc.perform(multipart("/file/media/tour/1/edit").file(changes)
                        .with(jwt().jwt(j -> j.subject("42"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void internalGalleryDetachRequiresTheLegacyKeyAndEventId() throws Exception {
        String path = "/file/internal/file/files/detach-tour-gallery/123";
        String key = "test-file-internal-key-012345678901234567890123456789";
        mvc.perform(delete(path).header("X-Event-Id", "event-123"))
                .andExpect(status().isUnauthorized());
        mvc.perform(delete(path).header("X-Internal-File-Key", key))
                .andExpect(status().isBadRequest());
        mvc.perform(delete(path).header("X-Internal-File-Key", key).header("X-Event-Id", "event-123"))
                .andExpect(status().isNoContent());
        org.mockito.Mockito.verify(fileService).detachTourGallery("123", "event-123");
    }

    @Test
    void internalGalleryInitialUploadPreservesTheProofAndMultipartContract() throws Exception {
        var file = new MockMultipartFile("files", "new.png", "image/png", new byte[]{1});
        when(fileService.uploadImageTour(eq("7"), any())).thenReturn(List.of());
        mvc.perform(multipart("/file/media/tour/7/initial").file(file)
                        .header("X-Tour-Gallery-Proof", "initial-proof")
                        .with(jwt().authorities(new SimpleGrantedAuthority("PERM:TOURS_CREATE"))))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(galleryAuthorization).require("initial", "7", "initial-proof");
        org.mockito.Mockito.verify(fileService).uploadImageTour("7", List.of(file));
    }

    @Test
    void tourGalleryEditRequiresSignedProofEvenWithPermission() throws Exception {
        var changes = new MockMultipartFile("changes", "", "application/json", "[]".getBytes());
        doThrow(new AccessDeniedException("missing proof")).when(galleryAuthorization).require(eq("edit"), eq("1"), any());

        mvc.perform(multipart("/file/media/tour/1/edit").file(changes)
                        .with(jwt().authorities(new SimpleGrantedAuthority("PERM:TOURS_UPDATE"))))
                .andExpect(status().isForbidden());

        doNothing().when(galleryAuthorization).require("edit", "1", "valid-proof");
        when(fileService.editTourImages(eq("1"), eq(List.of()), any())).thenReturn(List.<TourFileResponse>of());

        mvc.perform(multipart("/file/media/tour/1/edit").file(changes)
                        .header("X-Tour-Gallery-Proof", "valid-proof")
                        .with(jwt().authorities(new SimpleGrantedAuthority("PERM:TOURS_UPDATE"))))
                .andExpect(status().isOk());
    }
}
