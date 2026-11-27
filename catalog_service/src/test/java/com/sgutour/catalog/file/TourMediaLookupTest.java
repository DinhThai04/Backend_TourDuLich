package com.sgutour.catalog.file;

import com.sgutour.catalog.file.entity.FileMgmt;
import com.sgutour.catalog.file.mapper.FileMgmtMapper;
import com.sgutour.catalog.file.repository.FileMgmtRepository;
import com.sgutour.catalog.file.repository.FileReferenceRepository;
import com.sgutour.catalog.file.repository.FileRepository;
import com.sgutour.catalog.file.service.AvatarWritePolicy;
import com.sgutour.catalog.file.service.FileService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TourMediaLookupTest {

    @Test
    void batchesTourImagesAndExcludesNullOrBlankUrls() {
        FileMgmtRepository fileMgmtRepository = mock(FileMgmtRepository.class);
        var service = new FileService(
                mock(FileRepository.class),
                fileMgmtRepository,
                mock(FileReferenceRepository.class),
                mock(FileMgmtMapper.class),
                mock(JdbcTemplate.class),
                TestTransactionTemplate.immediate(),
                mock(AvatarWritePolicy.class));

        when(fileMgmtRepository.findActiveByTourIds(List.of("1", "2"))).thenReturn(List.of(
                FileMgmt.builder().id("f1").tourId("1").url("https://img/1a.webp").build(),
                FileMgmt.builder().id("f2").tourId("1").url(" ").build(),
                FileMgmt.builder().id("f3").tourId("2").url("https://img/2a.webp").build()));

        Map<Integer, List<String>> grouped = service.getToursImagesBatch(List.of(1, 2, 1));
        assertEquals(List.of("https://img/1a.webp"), grouped.get(1));
        assertEquals(List.of("https://img/2a.webp"), grouped.get(2));
        assertTrue(service.getToursImagesBatch(List.of()).isEmpty());
    }
}
