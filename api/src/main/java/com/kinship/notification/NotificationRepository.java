package com.kinship.notification;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class NotificationRepository {
    private final JdbcClient jdbc;

    public NotificationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insert(UUID userId, String type, String title, String body, String entityType, UUID entityId) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO notifications (id, user_id, type, title, body, entity_type, entity_id)
                        VALUES (:id, :userId, :type, :title, :body, :entityType, :entityId)
                        """)
                .param("id", id).param("userId", userId).param("type", type)
                .param("title", title).param("body", body).param("entityType", entityType)
                .param("entityId", entityId).update();
        return id;
    }

    /**
     * Busy group chats collapse into a single unread row per group so a
     * hundred messages do not produce a hundred notifications.
     */
    public NotificationRecord upsertGroupChat(UUID userId, UUID groupId, String title, String body) {
        UUID id = UUID.randomUUID();
        String groupKey = "chat:" + groupId;
        return jdbc.sql("""
                        INSERT INTO notifications (id, user_id, type, title, body, entity_type, entity_id, group_key, occurrence_count)
                        VALUES (:id, :userId, 'NEW_MESSAGE', :title, :body, 'GROUP', :groupId, :groupKey, 1)
                        ON CONFLICT (user_id, group_key) WHERE read_at IS NULL AND group_key IS NOT NULL
                        DO UPDATE SET occurrence_count = notifications.occurrence_count + 1,
                                      body = EXCLUDED.body,
                                      created_at = now()
                        RETURNING id, user_id, type, title, body, entity_type, entity_id, read_at, created_at
                        """)
                .param("id", id).param("userId", userId).param("title", title).param("body", body)
                .param("groupId", groupId).param("groupKey", groupKey)
                .query((rs, n) -> new NotificationRecord(
                        rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getString("type"), rs.getString("title"), rs.getString("body"),
                        rs.getString("entity_type"), rs.getObject("entity_id", UUID.class),
                        rs.getTimestamp("read_at") == null ? null : rs.getTimestamp("read_at").toInstant(),
                        rs.getTimestamp("created_at").toInstant()))
                .single();
    }

    public Optional<NotificationRecord> insertReminder(UUID userId, UUID eventId, String title, String body) {
        return jdbc.sql("""
                        INSERT INTO notifications (id, user_id, type, title, body, entity_type, entity_id)
                        VALUES (:id, :userId, 'RSVP_REMINDER', :title, :body, 'EVENT', :eventId)
                        ON CONFLICT (user_id, entity_id) WHERE type = 'RSVP_REMINDER' DO NOTHING
                        RETURNING id, user_id, type, title, body, entity_type, entity_id, read_at, created_at
                        """)
                .param("id", UUID.randomUUID()).param("userId", userId).param("title", title)
                .param("body", body).param("eventId", eventId)
                .query((rs, n) -> new NotificationRecord(
                        rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getString("type"), rs.getString("title"), rs.getString("body"),
                        rs.getString("entity_type"), rs.getObject("entity_id", UUID.class),
                        rs.getTimestamp("read_at") == null ? null : rs.getTimestamp("read_at").toInstant(),
                        rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    public Optional<NotificationRecord> find(UUID userId, UUID id) {
        return jdbc.sql("""
                        SELECT id, user_id, type, title, body, entity_type, entity_id, read_at, created_at
                          FROM notifications WHERE id = :id AND user_id = :userId
                        """)
                .param("id", id).param("userId", userId)
                .query((rs, n) -> new NotificationRecord(
                        rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getString("type"), rs.getString("title"), rs.getString("body"),
                        rs.getString("entity_type"), rs.getObject("entity_id", UUID.class),
                        rs.getTimestamp("read_at") == null ? null : rs.getTimestamp("read_at").toInstant(),
                        rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    public List<NotificationRecord> list(UUID userId, Instant before, int limit) {
        return jdbc.sql("""
                        SELECT id, user_id, type, title, body, entity_type, entity_id, read_at, created_at
                          FROM notifications
                         WHERE user_id = :userId
                           AND (CAST(:before AS timestamptz) IS NULL OR created_at < CAST(:before AS timestamptz))
                         ORDER BY created_at DESC
                         LIMIT :limit
                        """)
                .param("userId", userId)
                .param("before", before == null ? null : Timestamp.from(before))
                .param("limit", limit)
                .query((rs, n) -> new NotificationRecord(
                        rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                        rs.getString("type"), rs.getString("title"), rs.getString("body"),
                        rs.getString("entity_type"), rs.getObject("entity_id", UUID.class),
                        rs.getTimestamp("read_at") == null ? null : rs.getTimestamp("read_at").toInstant(),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    public int unreadCount(UUID userId) {
        Integer c = jdbc.sql("SELECT count(*) FROM notifications WHERE user_id = :userId AND read_at IS NULL")
                .param("userId", userId).query(Integer.class).single();
        return c == null ? 0 : c;
    }

    public void markRead(UUID userId, UUID id) {
        jdbc.sql("UPDATE notifications SET read_at = now() WHERE id = :id AND user_id = :userId")
                .param("id", id).param("userId", userId).update();
    }

    public void markAllRead(UUID userId) {
        jdbc.sql("UPDATE notifications SET read_at = now() WHERE user_id = :userId AND read_at IS NULL")
                .param("userId", userId).update();
    }

    public record NotificationRecord(UUID id, UUID userId, String type, String title, String body,
                                    String entityType, UUID entityId, Instant readAt, Instant createdAt) {
    }
}