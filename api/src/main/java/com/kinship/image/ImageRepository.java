package com.kinship.image;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ImageRepository {
    private final JdbcClient jdbc;

    public ImageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The caller owns the id because the storage key is derived from it. */
    public UUID insert(UUID id, UUID ownerUserId, String imageType, UUID groupId, UUID reviewId, String storageKey,
                       String thumbKey, String contentType, long sizeBytes, Integer width, Integer height) {
        jdbc.sql("""
                        INSERT INTO image_assets (id, owner_user_id, image_type, group_id, review_id, storage_key,
                                                  thumb_key, content_type, size_bytes, width, height)
                        VALUES (:id, :owner, :type, :groupId, :reviewId, :key, :thumb, :contentType, :size, :width, :height)
                        """)
                .param("id", id).param("owner", ownerUserId).param("type", imageType)
                .param("groupId", groupId).param("reviewId", reviewId).param("key", storageKey)
                .param("thumb", thumbKey).param("contentType", contentType).param("size", sizeBytes)
                .param("width", width).param("height", height).update();
        return id;
    }

    public Optional<ImageRecord> findById(UUID id) {
        return jdbc.sql("""
                        SELECT id, owner_user_id, image_type, group_id, review_id, storage_key, thumb_key,
                               content_type, size_bytes, width, height, created_at
                          FROM image_assets WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new ImageRecord(rs.getObject("id", UUID.class), rs.getObject("owner_user_id", UUID.class),
                        rs.getString("image_type"), rs.getObject("group_id", UUID.class),
                        rs.getObject("review_id", UUID.class), rs.getString("storage_key"), rs.getString("thumb_key"),
                        rs.getString("content_type"), rs.getLong("size_bytes"),
                        rs.getObject("width", Integer.class), rs.getObject("height", Integer.class),
                        rs.getTimestamp("created_at").toInstant()))
                .optional();
    }

    public int countByOwner(UUID ownerUserId) {
        Integer count = jdbc.sql("SELECT count(*) FROM image_assets WHERE owner_user_id = :owner")
                .param("owner", ownerUserId).query(Integer.class).single();
        return count == null ? 0 : count;
    }

    public void delete(UUID id) {
        jdbc.sql("DELETE FROM image_assets WHERE id = :id").param("id", id).update();
    }

    public record ImageRecord(UUID id, UUID ownerUserId, String imageType, UUID groupId, UUID reviewId,
                              String storageKey, String thumbKey, String contentType, long sizeBytes,
                              Integer width, Integer height, Instant createdAt) {
    }
}
