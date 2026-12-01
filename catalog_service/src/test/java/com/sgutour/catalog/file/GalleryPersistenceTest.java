package com.sgutour.catalog.file;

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
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase(
        replace = org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.datasource.url=jdbc:h2:mem:GalleryPersistenceTest;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class GalleryPersistenceTest {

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

    @BeforeEach
    void setup() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS file_inbox (
                    consumer VARCHAR(80) NOT NULL,
                    event_id VARCHAR(36) NOT NULL,
                    event_type VARCHAR(80) NOT NULL,
                    received_at TIMESTAMP(6) NOT NULL,
                    processed_at TIMESTAMP(6),
                    PRIMARY KEY (consumer, event_id)
                )
                """);
        service = new FileService(fileRepository, fileMgmtRepository, fileReferenceRepository,
                new FileMgmtMapperImpl(), jdbc, tx, avatarAccess);
    }

    @Test
    void detachTourGalleryWithInboxIsIdempotentAndMarksTourMediaDeleted() {
        FileMgmt img = fileMgmtRepository.saveAndFlush(FileMgmt.builder()
                .ownerId("")
                .tourId("1")
                .url("https://res.cloudinary.com/test/image/upload/v1/t1.png")
                .path("t1")
                .size(50L)
                .build());

        String eventId = UUID.randomUUID().toString();
        service.detachTourGallery("1", eventId);
        service.detachTourGallery("1", eventId);

        assertTrue(fileMgmtRepository.findByTourId("1").isEmpty());
        FileMgmt detached = fileMgmtRepository.findById(img.getId()).orElseThrow();
        assertEquals("null", detached.getTourId());
        assertEquals("", detached.getOwnerId());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM file_inbox WHERE event_id = ? AND processed_at IS NOT NULL",
                Integer.class, eventId));
    }
}
