package com.kinship.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Pushes new notifications to every open tab of one user. */
@Component
public class NotificationSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(NotificationSocketHandler.class);

    private final RedisMessageListenerContainer container;
    private final ObjectMapper objectMapper;
    private final Map<UUID, Set<WebSocketSession>> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, MessageListener> listeners = new ConcurrentHashMap<>();

    public NotificationSocketHandler(RedisMessageListenerContainer container, ObjectMapper objectMapper) {
        this.container = container;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Integer error = (Integer) session.getAttributes().get(NotificationHandshakeInterceptor.ERROR);
        if (error != null) {
            session.close(new CloseStatus(error));
            return;
        }
        UUID userId = (UUID) session.getAttributes().get(NotificationHandshakeInterceptor.USER_ID);
        sessions.computeIfAbsent(userId, id -> ConcurrentHashMap.newKeySet()).add(session);
        subscribe(userId);
        send(session, Map.of("type", "ready"));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (message.getPayload().contains("ping")) {
            send(session, Map.of("type", "pong"));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        UUID userId = (UUID) session.getAttributes().get(NotificationHandshakeInterceptor.USER_ID);
        if (userId == null) {
            return;
        }
        Set<WebSocketSession> userSessions = sessions.get(userId);
        if (userSessions != null) {
            userSessions.remove(session);
        }
        if (userSessions == null || userSessions.isEmpty()) {
            sessions.remove(userId);
            MessageListener listener = listeners.remove(userId);
            if (listener != null) {
                container.removeMessageListener(listener, new ChannelTopic("notifications:" + userId));
            }
        }
    }

    private void subscribe(UUID userId) {
        listeners.computeIfAbsent(userId, id -> {
            MessageListener listener = (message, pattern) -> broadcast(id, message);
            container.addMessageListener(listener, new ChannelTopic("notifications:" + id));
            return listener;
        });
    }

    private void broadcast(UUID userId, Message message) {
        Set<WebSocketSession> userSessions = sessions.get(userId);
        if (userSessions == null) {
            return;
        }
        String payload = new String(message.getBody(), StandardCharsets.UTF_8);
        for (WebSocketSession session : userSessions) {
            send(session, payload);
        }
    }

    private void send(WebSocketSession session, Object payload) {
        try {
            String text = payload instanceof String value ? value : objectMapper.writeValueAsString(payload);
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(text.getBytes(StandardCharsets.UTF_8)));
                }
            }
        } catch (Exception e) {
            log.debug("notification_ws_write_failed session_id={}", session.getId());
        }
    }
}
