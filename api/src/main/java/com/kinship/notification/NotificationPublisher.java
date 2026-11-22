package com.kinship.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Fans a notification out to the user's open tabs through the same Redis
 * instance used by group chat. Delivery is best effort: the row is already in
 * PostgreSQL, so a missed frame is picked up by the next poll.
 */
@Service
public class NotificationPublisher {

    private static final Logger log = LoggerFactory.getLogger(NotificationPublisher.class);
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public NotificationPublisher(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public void publishAfterCommit(NotificationRepository.NotificationRecord row) {
        Runnable task = () -> publish(row);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private void publish(NotificationRepository.NotificationRecord row) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("type", "notification");
            payload.put("id", row.id().toString());
            payload.put("kind", row.type());
            payload.put("title", row.title());
            payload.put("body", row.body());
            payload.put("entity_type", row.entityType());
            payload.put("entity_id", row.entityId() == null ? null : row.entityId().toString());
            payload.put("created_at", row.createdAt().toString());
            redis.convertAndSend("notifications:" + row.userId(), objectMapper.writeValueAsString(payload));
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e) {
            log.debug("notification_publish_failed user_id={} reason={}", row.userId(), e.getClass().getSimpleName());
        }
    }
}
