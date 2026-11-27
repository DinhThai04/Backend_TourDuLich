package com.sgutour.catalog.file;

import com.sgutour.catalog.file.dto.FileInfo;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LocationImageTest {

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

        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", out);
        pngBytes = out.toByteArray();

        service = new FileService(fileRepository, fileMgmtRepository, fileReferenceRepository,
                new FileMgmtMapperImpl(), jdbc, tx, avatarAccess);
    }

    @Test
    void uploadingNewLocationImageDetachesPreviousImageAndTracksReference() throws Exception {
        when(fileRepository.store(any())).thenAnswer(inv -> {
            String key = UUID.randomUUID().toString();
            return FileInfo.builder()
                    .name("loc.png")
                    .size((long) pngBytes.length)
                    .contentType("image/png")
                    .path(key)
                    .url("https://res.cloudinary.com/test/image/upload/v1/" + key + ".png")
                    .build();
        });

        var first = service.uploadFile(new MockMultipartFile("file", "1.png", "image/png", pngBytes), 12);
        var second = service.uploadFile(new MockMultipartFile("file", "2.png", "image/png", pngBytes), 12);

        var active = fileMgmtRepository.findByLocationId(12);
        assertEquals(1, active.size());
        assertEquals(second.getUrl(), active.getFirst().getUrl());

        var detached = fileMgmtRepository.findAll().stream()
                .filter(f -> first.getUrl().equals(f.getUrl()))
                .findFirst()
                .orElseThrow();
        assertNull(detached.getLocationId());

        assertThrows(IllegalArgumentException.class, () ->
                service.uploadFile(new MockMultipartFile("file", "bad.png", "image/png", pngBytes), 0));
    }
}
