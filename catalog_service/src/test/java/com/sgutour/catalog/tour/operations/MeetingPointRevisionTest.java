package com.sgutour.catalog.tour.operations;
import com.sgutour.catalog.common.operations.OperationAudit;
import com.sgutour.catalog.common.operations.CatalogAdminAuditEvents;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class MeetingPointRevisionTest {
    private static PlatformTransactionManager noopTxManager() {
        return new AbstractPlatformTransactionManager() {
            @Override protected Object doGetTransaction() { return new Object(); }
            @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
            @Override protected void doCommit(DefaultTransactionStatus status) {}
            @Override protected void doRollback(DefaultTransactionStatus status) {}
        };
    }

    @Test void editingOnlyOneStopKeepsOtherSelectionsAndRestoringContentDoesNotRestoreOldKey() {
        var jdbc = mock(JdbcTemplate.class);
        var adminAudit = mock(CatalogAdminAuditEvents.class);
        var service = new MeetingPointService(jdbc, mock(OperationAudit.class), adminAudit, noopTxManager());
        when(jdbc.queryForList(anyString(), eq(1))).thenReturn(List.of(Map.of("id", 1)));
        var oldA = new DepartureMeetingPoint("A", null, LocalTime.of(6, 0), null, "original-a");
        var oldB = new DepartureMeetingPoint("B", null, LocalTime.of(6, 15), null, "original-b");
        var movedA = new DepartureMeetingPoint("A", null, LocalTime.of(6, 5), null);

        options(jdbc, List.of(oldA, oldB));
        var afterEdit = service.replace(1, List.of(oldB, movedA));
        assertEquals(oldB.confirmationKey(), afterEdit.getFirst().confirmationKey());
        assertNotEquals(oldA.confirmationKey(), afterEdit.getLast().confirmationKey());

        options(jdbc, afterEdit);
        var restored = service.replace(1, List.of(oldA, oldB));
        assertNotEquals(oldA.confirmationKey(), restored.getFirst().confirmationKey());
        assertNotEquals(afterEdit.getLast().confirmationKey(), restored.getFirst().confirmationKey());
        assertEquals(oldB.confirmationKey(), restored.getLast().confirmationKey());

        options(jdbc, List.of(oldB));
        var reinserted = service.replace(1, List.of(oldB, oldA));
        assertNotEquals(oldA.confirmationKey(), reinserted.getLast().confirmationKey());
    }

    @Test void replaceRejectsEmptyListOnOpenDepartureButAllowsDraftAndReplacementOnly() {
        var jdbc = mock(JdbcTemplate.class);
        var adminAudit = mock(CatalogAdminAuditEvents.class);
        var service = new MeetingPointService(jdbc, mock(OperationAudit.class), adminAudit, noopTxManager());
        var existing = new DepartureMeetingPoint("A", null, LocalTime.of(6, 0), null, "rev-a");
        options(jdbc, List.of(existing));

        when(jdbc.queryForList(anyString(), eq(1)))
                .thenReturn(List.of(Map.of("id", 1, "operational_status", "OPEN", "tour_code", "TOUR-1")));
        var conflict = assertThrows(ResponseStatusException.class, () -> service.replace(1, List.of()));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());

        when(jdbc.queryForList(anyString(), eq(1)))
                .thenReturn(List.of(Map.of("id", 1, "operational_status", "DRAFT", "tour_code", "TOUR-1")));
        assertTrue(service.replace(1, List.of()).isEmpty());

        options(jdbc, List.of(existing));
        when(jdbc.queryForList(anyString(), eq(1)))
                .thenReturn(List.of(Map.of("id", 1, "operational_status", "REPLACEMENT_ONLY", "tour_code", "TOUR-1")));
        assertTrue(service.replace(1, List.of()).isEmpty());
    }

    @Test void putRequiresArrivalTimeWithAddressAndRejectsClearingLastStopOnOpen() {
        var jdbc = mock(JdbcTemplate.class);
        var service = new MeetingPointService(jdbc, mock(OperationAudit.class), mock(CatalogAdminAuditEvents.class), noopTxManager());

        var bad = assertThrows(ResponseStatusException.class,
                () -> service.put(1, new DepartureMeetingPoint("Bến xe", null, null, null)));
        assertEquals(HttpStatus.BAD_REQUEST, bad.getStatusCode());

        when(jdbc.queryForList(anyString(), eq(1)))
                .thenReturn(List.of(Map.of("id", 1, "operational_status", "OPEN", "tour_code", "TOUR-1")));
        options(jdbc, List.of(new DepartureMeetingPoint("Bến xe", null, LocalTime.of(6, 0), null, "rev-1")));
        var conflict = assertThrows(ResponseStatusException.class,
                () -> service.put(1, new DepartureMeetingPoint(null, null, null, null)));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
    }

    @Test void resolvesActorOutsideTransactionAndEmitsAdminAuditOnUpdateAndDelete() {
        var jdbc = mock(JdbcTemplate.class);
        var adminAudit = mock(CatalogAdminAuditEvents.class);
        var txManager = spy(noopTxManager());
        var actor = new CatalogAdminAuditEvents.Actor(9L, "admin", "SUPER_ADMIN", true);
        when(adminAudit.currentActor()).thenReturn(actor);
        var service = new MeetingPointService(jdbc, mock(OperationAudit.class), adminAudit, txManager);
        when(jdbc.queryForList(anyString(), eq(1)))
                .thenReturn(List.of(Map.of("id", 1, "operational_status", "DRAFT", "tour_code", "NDSGN-001")));
        var stopA = new DepartureMeetingPoint("A", null, LocalTime.of(6, 0), null, "rev-a");
        var stopB = new DepartureMeetingPoint("B", null, LocalTime.of(6, 30), null, "rev-b");
        options(jdbc, List.of(stopA));

        var updated = service.replace(1, List.of(stopA, stopB));
        InOrder order = inOrder(adminAudit, txManager);
        order.verify(adminAudit).currentActor();
        order.verify(txManager).getTransaction(any());
        order.verify(adminAudit).record(eq(actor), eq("MEETING_POINTS_UPDATED"), eq("OPERATIONS"),
                eq("DEPARTURE"), eq(1L), eq("Chuyến NDSGN-001"), anyString(), isNull(), anyMap(), anyMap());

        options(jdbc, updated);
        service.replace(1, List.of(updated.getFirst()));
        verify(adminAudit).record(eq(actor), eq("MEETING_POINT_DELETED"), eq("OPERATIONS"),
                eq("DEPARTURE"), eq(1L), eq("Chuyến NDSGN-001"), anyString(), isNull(), anyMap(), anyMap());
    }

    @Test void putRejectsDuplicateAddressAndArrivalTimeMatchingExistingExtraStop() {
        var jdbc = mock(JdbcTemplate.class);
        var service = new MeetingPointService(jdbc, mock(OperationAudit.class), mock(CatalogAdminAuditEvents.class), noopTxManager());
        when(jdbc.queryForList(anyString(), eq(1)))
                .thenReturn(List.of(Map.of("id", 1, "operational_status", "OPEN", "tour_code", "TOUR-1")));
        var stop1 = new DepartureMeetingPoint("Cổng chính", null, LocalTime.of(6, 0), null, "rev-1");
        var stop2 = new DepartureMeetingPoint("Bến xe Miền Đông", null, LocalTime.of(6, 30), null, "rev-2");
        options(jdbc, List.of(stop1, stop2));

        var duplicate = assertThrows(ResponseStatusException.class,
                () -> service.put(1, new DepartureMeetingPoint("  bến xe miền đông ", null, LocalTime.of(6, 30), null)));
        assertEquals(HttpStatus.BAD_REQUEST, duplicate.getStatusCode());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @SuppressWarnings("unchecked")
    private static void options(JdbcTemplate jdbc, List<DepartureMeetingPoint> points) {
        when(jdbc.query(contains("UNION ALL"), any(RowMapper.class), eq(1), eq(1))).thenReturn(points);
    }
}
