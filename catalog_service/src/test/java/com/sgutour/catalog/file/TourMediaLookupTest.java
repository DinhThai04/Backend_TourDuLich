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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TourMediaLookupTest {

    @Test
    void batchesAndDeduplicatesRequestedTourIds() {
        FileMgmtRepository fileMgmtRepository = mock(FileMgmtRepository.class);
        var service = new FileService(
                mock(FileRepository.class),
                fileMgmtRepository,
                mock(FileReferenceRepository.class),
                mock(FileMgmtMapper.class),
                mock(JdbcTemplate.class),
                TestTransactionTemplate.immediate(),
                mock(AvatarWritePolicy.class));

        when(fileMgmtRepository.findByTourIdInOrderByIdAsc(List.of("1", "2"))).thenReturn(List.of(
                FileMgmt.builder().id("f1").tourId("1").url("https://img/1a.webp").build(),
                FileMgmt.builder().id("f3").tourId("2").url("https://img/2a.webp").build()));

        assertEquals(List.of("https://img/1a.webp", "https://img/2a.webp"),
                service.getTourMedia(List.of("2", "1", "01")).stream()
                        .map(com.sgutour.catalog.file.dto.response.TourFileResponse::getUrl).toList());
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> service.getTourMedia(List.of()));
    }
}
