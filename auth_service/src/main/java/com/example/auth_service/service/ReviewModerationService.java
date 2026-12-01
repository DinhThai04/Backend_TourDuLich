package com.example.auth_service.service;

import com.corundumstudio.socketio.SocketIOServer;
import com.example.auth_service.entity.Review.ModerationStatus;
import com.example.auth_service.mapper.ReviewMapper;
import com.example.auth_service.operations.AdminAuditEvents;
import com.example.auth_service.repository.ReviewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@Service
@RequiredArgsConstructor
public class ReviewModerationService {
    private final ReviewRepository reviews;
    private final AdminAuditEvents audit;
    private final ReviewMapper mapper;
    private final SocketIOServer sockets;

    @Transactional
    public void update(long id, ModerationStatus status, ModerationStatus expected) {
        if (id <= 0 || status == null || status == ModerationStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chỉ có thể duyệt hoặc ẩn đánh giá.");
        }
        var review = reviews.findForModeration(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy đánh giá."));
        var before = review.getModerationStatus();
        if (before == status) return;
        if (before != expected) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Đánh giá vừa được cập nhật. Vui lòng tải lại.");
        }
        review.setModerationStatus(status);
        audit.record("REVIEW_MODERATED", "CONTENT", "REVIEW", id, "Đánh giá #" + id,
                status == ModerationStatus.APPROVED ? "Duyệt và công khai đánh giá" : "Ẩn đánh giá",
                null, Map.of("moderationStatus", before), Map.of("moderationStatus", status));

        boolean visible = status == ModerationStatus.APPROVED;
        String room = "tour_" + review.getTourId();
        Object payload = visible ? mapper.toResponse(review) : Map.of("id", id, "tourId", review.getTourId());
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    sockets.getRoomOperations(room).sendEvent(visible ? "new_review" : "review_hidden", payload);
                } catch (RuntimeException ignored) {
                    // A socket outage does not change a committed moderation decision.
                }
            }
        });
    }
}
