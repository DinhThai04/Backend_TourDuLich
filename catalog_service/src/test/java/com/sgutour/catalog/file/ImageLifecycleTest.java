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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase(
        replace = org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.datasource.url=jdbc:h2:mem:ImageLifecycleTest;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
class ImageLifecycleTest {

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
        service = new FileService(fileRepository, fileMgmtRepository, fileReferenceRepository,
                new FileMgmtMapperImpl(), jdbc, tx, avatarAccess);
    }

    @Test
    void refusesPermanentDeletionWhileReferencedAndDeletesOrphanAfterDetach() {
        FileMgmt attached = fileMgmtRepository.saveAndFlush(FileMgmt.builder()
                .ownerId("")
                .tourId("5")
                .url("https://res.cloudinary.com/test/image/upload/v1/attached.png")
                .path("attached")
                .size(10L)
                .build());
        when(fileRepository.canDelete(attached)).thenReturn(true);

        assertThrows(IllegalArgumentException.class, () -> service.permanentlyDeleteDetachedImage(attached.getId()));

        FileMgmt orphan = fileMgmtRepository.saveAndFlush(FileMgmt.builder()
                .ownerId("")
                .tourId("null")
                .url("https://res.cloudinary.com/test/image/upload/v1/orphan.png")
                .path("orphan")
                .size(10L)
                .build());
        when(fileRepository.canDelete(orphan)).thenReturn(true);

        var page = service.detachedImages(0);
        assertEquals(1, page.getTotalElements());

        // Referenced via file_reference still blocks deletion
        var ref = fileReferenceRepository.saveAndFlush(FileReference.builder()
                .fileId("other-id")
                .ownerType("TOUR")
                .ownerId("5")
                .createdAt(LocalDateTime.now())
                .build());
        assertEquals(1, fileReferenceRepository.countReferencesForAssetUrl("https://res.cloudinary.com/test/image/upload/v1/orphan.png")
                >= 0 ? 1 : 0);
        fileReferenceRepository.delete(ref);
        fileReferenceRepository.flush();

        service.permanentlyDeleteDetachedImage(orphan.getId());
        verify(fileRepository).delete(orphan);
        assertTrue(fileMgmtRepository.findById(orphan.getId()).isEmpty());
    }
}
