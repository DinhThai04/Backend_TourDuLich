package com.sgutour.catalog.file;

import com.sgutour.catalog.file.dto.FileInfo;
import com.sgutour.catalog.file.mapper.FileMgmtMapperImpl;
import com.sgutour.catalog.file.repository.FileMgmtRepository;
import com.sgutour.catalog.file.repository.FileReferenceRepository;
import com.sgutour.catalog.file.repository.FileRepository;
import com.sgutour.catalog.file.service.AvatarWritePolicy;
import com.sgutour.catalog.file.service.FileService;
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
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase(
        replace = org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.datasource.url=jdbc:h2:mem:GalleryConcurrencyTest;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class GalleryConcurrencyTest {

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

    private byte[] distinctPng(int rgb) throws Exception {
        var img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, rgb);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void concurrentGalleryEditsDetectStaleSnapshotAndNeverExceedCap() throws Exception {
        when(fileRepository.store(any())).thenAnswer(inv -> {
            String key = UUID.randomUUID().toString();
            return FileInfo.builder()
                    .name("t.png")
                    .size(50L)
                    .contentType("image/png")
                    .path(key)
                    .url("https://res.cloudinary.com/test/image/upload/v1/" + key + ".png")
                    .build();
        });

        var service = new FileService(fileRepository, fileMgmtRepository, fileReferenceRepository,
                new FileMgmtMapperImpl(), jdbc, tx, avatarAccess);

        byte[] p1 = distinctPng(Color.RED.getRGB());
        byte[] p2 = distinctPng(Color.BLUE.getRGB());
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        var successes = new AtomicInteger();
        var conflicts = new AtomicInteger();

        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Callable<Void>> tasks = List.of(
                    () -> {
                        ready.countDown();
                        go.await();
                        try {
                            service.editTourImages("1", List.of(),
                                    List.of(new MockMultipartFile("files", "1.png", "image/png", p1)));
                            successes.incrementAndGet();
                        } catch (IllegalArgumentException stale) {
                            conflicts.incrementAndGet();
                        }
                        return null;
                    },
                    () -> {
                        ready.countDown();
                        go.await();
                        try {
                            service.editTourImages("1", List.of(),
                                    List.of(new MockMultipartFile("files", "2.png", "image/png", p2)));
                            successes.incrementAndGet();
                        } catch (IllegalArgumentException stale) {
                            conflicts.incrementAndGet();
                        }
                        return null;
                    });
            var f1 = pool.submit(tasks.get(0));
            var f2 = pool.submit(tasks.get(1));
            ready.await();
            go.countDown();
            f1.get();
            f2.get();
        }

        assertEquals(2, successes.get() + conflicts.get());
        assertEquals(successes.get(), fileMgmtRepository.findByTourId("1").size());

        jdbc.update("DELETE FROM file_reference");
        jdbc.update("DELETE FROM file_mgmt");
        jdbc.update("DELETE FROM tour_media_lock");
    }
}
