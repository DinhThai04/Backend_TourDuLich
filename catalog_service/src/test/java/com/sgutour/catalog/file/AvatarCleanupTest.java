package com.sgutour.catalog.file;

import com.sgutour.catalog.file.entity.FileMgmt;
import com.sgutour.catalog.file.entity.FileReference;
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
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase(
        replace = org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.datasource.url=jdbc:h2:mem:AvatarCleanupTest;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class AvatarCleanupTest {

    @Autowired
    FileMgmtRepository fileMgmtRepository;

    @Autowired
    FileReferenceRepository fileReferenceRepository;

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    jakarta.persistence.EntityManager entities;

    @Autowired
    TransactionTemplate tx;

    @MockBean
    FileRepository fileRepository;

    @MockBean
    AvatarWritePolicy avatarAccess;

    private FileService service;

    @BeforeEach
    void setup() {
        service = new FileService(fileRepository, fileMgmtRepository, fileReferenceRepository,
                new FileMgmtMapperImpl(), jdbc, tx, avatarAccess);
    }

    @Test
    void cleanupReferencesMarksAvatarDeletedAndDetachesOwnerFile() {
        FileMgmt avatar = fileMgmtRepository.saveAndFlush(FileMgmt.builder()
                .ownerId("7")
                .avatarOwnerId("7")
                .tourId("null")
                .url("https://res.cloudinary.com/test/image/upload/v1/avt7.webp")
                .path("avt7")
                .size(200L)
                .build());
        fileReferenceRepository.saveAndFlush(FileReference.builder()
                .fileId(avatar.getId())
                .ownerType("AVATAR")
                .ownerId("7")
                .createdAt(LocalDateTime.now())
                .build());

        service.cleanupReferences("7");

        entities.clear();
        assertTrue(fileMgmtRepository.findByAvatarOwnerId("7").isEmpty());
        FileMgmt reloaded = fileMgmtRepository.findById(avatar.getId()).orElseThrow();
        assertNull(reloaded.getAvatarOwnerId());
        assertEquals("", reloaded.getOwnerId());
        assertTrue(fileReferenceRepository.findByFileId(avatar.getId()).isEmpty());
        assertNotNull(jdbc.queryForObject(
                "SELECT deleted_at FROM avatar_media_lock WHERE owner_id = '7'", LocalDateTime.class));
    }
}
