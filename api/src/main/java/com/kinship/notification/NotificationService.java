package com.kinship.notification;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class NotificationService {
    private final NotificationRepository repo;
    private final NotificationPublisher publisher;

    public NotificationService(NotificationRepository repo, NotificationPublisher publisher) {
        this.repo = repo;
        this.publisher = publisher;
    }

    @Transactional
    public void notify(UUID userId, String type, String title, String body, String entityType, UUID entityId) {
        if (userId == null) {
            return;
        }
        UUID id = repo.insert(userId, type, title, body, entityType, entityId);
        repo.find(userId, id).ifPresent(publisher::publishAfterCommit);
    }

    /** Batch a busy group chat into one unread notification per recipient. */
    @Transactional
    public void notifyChatMessage(UUID recipientId, UUID actorId, UUID groupId, String groupName,
                                  String senderName, String preview) {
        if (recipientId == null || recipientId.equals(actorId)) {
            return;
        }
        String title = "New messages in " + groupName;
        String body = senderName + ": " + preview;
        NotificationRepository.NotificationRecord row = repo.upsertGroupChat(recipientId, groupId, title, body);
        publisher.publishAfterCommit(row);
    }

    @Transactional
    public void notifyReminder(UUID userId, UUID eventId, String title, String groupName) {
        repo.insertReminder(userId, eventId, "Coming up: " + title,
                groupName + " meets in about a day")
                .ifPresent(publisher::publishAfterCommit);
    }

    @Transactional(readOnly = true)
    public NotificationPage list(UUID userId, Instant before, int limit) {
        List<NotificationRepository.NotificationRecord> rows = repo.list(userId, before, limit + 1);
        boolean more = rows.size() > limit;
        List<NotificationRepository.NotificationRecord> selected = more ? rows.subList(0, limit) : rows;
        String next = more && !selected.isEmpty() ? selected.get(selected.size() - 1).createdAt().toString() : null;
        return new NotificationPage(selected.stream().map(this::toDto).toList(), repo.unreadCount(userId), next);
    }

    @Transactional
    public void markRead(UUID userId, UUID id) {
        repo.markRead(userId, id);
    }

    @Transactional
    public void markAllRead(UUID userId) {
        repo.markAllRead(userId);
    }

    private NotificationDto toDto(NotificationRepository.NotificationRecord r) {
        return new NotificationDto(r.id(), r.type(), r.title(), r.body(), r.entityType(), r.entityId(), r.readAt(), r.createdAt());
    }

    public record NotificationDto(UUID id, String type, String title, String body, String entityType, UUID entityId, Instant readAt, Instant createdAt) {
    }

    public record NotificationPage(List<NotificationDto> items, int unreadCount, String nextPageToken) {
    }
}
