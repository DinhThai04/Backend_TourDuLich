package com.sgutour.catalog.file;

import com.sgutour.catalog.file.dto.FileInfo;
import com.sgutour.catalog.file.entity.FileMgmt;
import com.sgutour.catalog.file.mapper.FileMgmtMapperImpl;
import com.sgutour.catalog.file.repository.FileMgmtRepository;
import com.sgutour.catalog.file.repository.FileReferenceRepository;
import com.sgutour.catalog.file.repository.FileRepository;
import com.sgutour.catalog.file.service.AvatarWritePolicy;
import com.sgutour.catalog.file.service.FileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase(
        replace = org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.datasource.url=jdbc:h2:mem:GalleryEditTest;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GalleryEditTest {

    @Autowired
    FileMgmtRepository fileMgmtRepository;

    @Autowired
    FileReferenceRepository fileReferenceRepository;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate tx;

    @MockBean
    FileRepository fileRepository;

    @MockBean
    AvatarWritePolicy avatarAccess;

    private FileService service;
    private byte[] pngBytes;

    @BeforeEach
    void setup() throws Exception {
        jdbc.update("DELETE FROM file_reference");
        jdbc.update("DELETE FROM file_mgmt");
        jdbc.update("DELETE FROM tour_media_lock");

        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
        pngBytes = out.toByteArray();

        service = new FileService(fileRepository, fileMgmtRepository, fileReferenceRepository,
                new FileMgmtMapperImpl(), jdbc, tx, avatarAccess);
    }

    @Test
    void detachesRemovedUrlsAddsNewImagesAndSkipsDuplicates() throws Exception {
        when(fileRepository.store(any())).thenAnswer(inv -> {
            String key = UUID.randomUUID().toString();
            return FileInfo.builder()
                    .name("g.png")
                    .size((long) pngBytes.length)
                    .contentType("image/png")
                    .path(key)
                    .url("https://res.cloudinary.com/test/image/upload/v1/" + key + ".png")
                    .build();
        });

        FileMgmt initial = fileMgmtRepository.saveAndFlush(FileMgmt.builder()
                .ownerId("")
                .tourId("10")
                .url("https://res.cloudinary.com/test/image/upload/v1/old.png")
                .path("old")
                .size(100L)
                .build());

        var result = service.editTourImages(
                "10",
                List.of(initial.getUrl()),
                List.of(
                        new MockMultipartFile("files", "a.png", "image/png", pngBytes),
                        new MockMultipartFile("files", "dup.png", "image/png", pngBytes)));

        assertEquals(1, result.size());
        assertEquals("null", fileMgmtRepository.findById(initial.getId()).orElseThrow().getTourId());
        assertThrows(IllegalArgumentException.class, () ->
                service.editTourImages("10", List.of("https://res.cloudinary.com/test/image/upload/v1/missing.png"), List.of()));
    }
}
