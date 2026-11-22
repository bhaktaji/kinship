package com.kinship.notification;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import com.kinship.common.api.ApiException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;

/** Single-use tickets for the per-user notification socket. */
@Service
public class NotificationTicketService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();
    private static final Duration TTL = Duration.ofSeconds(60);

    private final StringRedisTemplate redis;

    public NotificationTicketService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public Issued issue(UUID userId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String ticket = BASE64.encodeToString(bytes);
        try {
            redis.opsForValue().set(key(ticket), userId.toString(), TTL);
        } catch (DataAccessException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                    "Realtime store unavailable");
        }
        return new Issued(ticket, TTL.toSeconds());
    }

    public Optional<UUID> consume(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        try {
            String value = redis.opsForValue().getAndDelete(key(ticket));
            return value == null ? Optional.empty() : Optional.of(UUID.fromString(value));
        } catch (DataAccessException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                    "Realtime store unavailable");
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private String key(String ticket) {
        try {
            return "ws_notification_ticket:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(ticket.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public record Issued(String ticket, long expiresIn) {
    }
}
