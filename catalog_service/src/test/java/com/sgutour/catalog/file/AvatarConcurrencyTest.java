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
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase(
        replace = org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase.Replace.NONE)
@DataJpaTest(properties = "spring.datasource.url=jdbc:h2:mem:AvatarConcurrencyTest;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AvatarConcurrencyTest {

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

    @Test
    void concurrentAvatarUploadsLeaveSingleActiveAvatarWithMonotonicVersions() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", bytes);
        byte[] png = bytes.toByteArray();

        when(fileRepository.store(any())).thenAnswer(inv -> {
            String key = UUID.randomUUID().toString();
            return FileInfo.builder()
                    .name("avt.png")
                    .size((long) png.length)
                    .contentType("image/png")
                    .path(key)
                    .url("https://res.cloudinary.com/test/image/upload/v1/" + key + ".png")
                    .build();
        });

        var service = new FileService(fileRepository, fileMgmtRepository, fileReferenceRepository,
                new FileMgmtMapperImpl(), jdbc, tx, avatarAccess);

        int threads = 4;
        var ready = new CountDownLatch(threads);
        var go = new CountDownLatch(1);
        Set<Long> versions = ConcurrentHashMap.newKeySet();

        try (var pool = Executors.newFixedThreadPool(threads)) {
            List<Callable<Void>> tasks = java.util.stream.IntStream.range(0, threads)
                    .mapToObj(i -> (Callable<Void>) () -> {
                        ready.countDown();
                        go.await();
                        var res = service.uploadAvt("99", new MockMultipartFile("file", "a.png", "image/png", png));
                        versions.add(res.getAvatarVersion());
                        return null;
                    })
                    .toList();
            var futures = tasks.stream().map(pool::submit).toList();
            ready.await();
            go.countDown();
            for (var f : futures) {
                f.get();
            }
        }

        assertEquals(threads, versions.size());
        assertTrue(fileMgmtRepository.findByAvatarOwnerId("99").isPresent());
        assertEquals(1, fileReferenceRepository.findAll().stream()
                .filter(r -> "AVATAR".equals(r.getOwnerType()) && "99".equals(r.getOwnerId()))
                .count());

        jdbc.update("DELETE FROM file_reference");
        jdbc.update("DELETE FROM file_mgmt");
        jdbc.update("DELETE FROM avatar_media_lock");
    }
}
