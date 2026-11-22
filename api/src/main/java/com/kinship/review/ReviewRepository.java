package com.kinship.review;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class ReviewRepository {

    private static final String SELECT = """
            SELECT r.id, r.occurrence_id, r.group_id, r.user_id, r.overall_rating, r.atmosphere_rating,
                   r.organization_rating, r.feedback, r.vibe_tags::text AS tags, r.created_at, r.updated_at,
                   r.edited_until, r.hidden,
                   u.display_name AS author_name, u.profile_photo_asset_id AS author_photo,
                   COALESCE((SELECT array_agg(ia.id ORDER BY ia.created_at)
                               FROM image_assets ia WHERE ia.review_id = r.id), '{}') AS photo_ids
              FROM reviews r JOIN users u ON u.id = r.user_id
            """;

    private final JdbcClient jdbc;

    public ReviewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insert(UUID occurrenceId, UUID groupId, UUID userId, int overall, int atmosphere, int organization,
                       String feedback, String vibeTagsJson, Instant editedUntil) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO reviews (id, occurrence_id, group_id, user_id, overall_rating, atmosphere_rating,
                                             organization_rating, feedback, vibe_tags, edited_until)
                        VALUES (:id, :occ, :groupId, :userId, :overall, :atmosphere, :org, :feedback,
                                CAST(:tags AS jsonb), :editedUntil)
                        """)
                .param("id", id).param("occ", occurrenceId).param("groupId", groupId).param("userId", userId)
                .param("overall", overall).param("atmosphere", atmosphere).param("org", organization)
                .param("feedback", feedback).param("tags", vibeTagsJson).param("editedUntil", Timestamp.from(editedUntil))
                .update();
        return id;
    }

    public Optional<ReviewRecord> findByOccurrenceAndUser(UUID occurrenceId, UUID userId) {
        return jdbc.sql(SELECT + " WHERE r.occurrence_id = :occ AND r.user_id = :userId")
                .param("occ", occurrenceId).param("userId", userId)
                .query(this::map).optional();
    }

    public Optional<ReviewRecord> findOwned(UUID id, UUID userId) {
        return jdbc.sql(SELECT + " WHERE r.id = :id AND r.user_id = :userId")
                .param("id", id).param("userId", userId)
                .query(this::map).optional();
    }

    public Optional<ReviewRecord> findVisible(UUID id) {
        return jdbc.sql(SELECT + " WHERE r.id = :id AND r.hidden = false")
                .param("id", id).query(this::map).optional();
    }

    public List<ReviewRecord> listByGroup(UUID groupId, int limit) {
        return jdbc.sql(SELECT + " WHERE r.group_id = :groupId AND r.hidden = false ORDER BY r.created_at DESC LIMIT :limit")
                .param("groupId", groupId).param("limit", limit)
                .query(this::map).list();
    }

    public void update(UUID id, int overall, int atmosphere, int organization, String feedback, String vibeTagsJson) {
        jdbc.sql("""
                        UPDATE reviews
                           SET overall_rating = :overall, atmosphere_rating = :atmosphere,
                               organization_rating = :org, feedback = :feedback,
                               vibe_tags = CAST(:tags AS jsonb), updated_at = now()
                         WHERE id = :id
                        """)
                .param("id", id).param("overall", overall).param("atmosphere", atmosphere)
                .param("org", organization).param("feedback", feedback).param("tags", vibeTagsJson).update();
    }

    public ReviewSummary summaryByGroup(UUID groupId) {
        return jdbc.sql("""
                        SELECT count(*) AS cnt,
                               coalesce(avg(overall_rating),0) AS avg_overall,
                               coalesce(avg(atmosphere_rating),0) AS avg_atm,
                               coalesce(avg(organization_rating),0) AS avg_org
                          FROM reviews WHERE group_id = :groupId AND hidden = false
                        """)
                .param("groupId", groupId)
                .query((rs, n) -> new ReviewSummary(rs.getInt("cnt"), rs.getDouble("avg_overall"),
                        rs.getDouble("avg_atm"), rs.getDouble("avg_org")))
                .single();
    }

    public List<VibeTagCount> topVibeTags(UUID groupId, int limit) {
        return jdbc.sql("""
                        SELECT tag, count(*) AS uses
                          FROM reviews r, jsonb_array_elements_text(r.vibe_tags) AS tag
                         WHERE r.group_id = :groupId AND r.hidden = false
                         GROUP BY tag ORDER BY uses DESC, tag ASC LIMIT :limit
                        """)
                .param("groupId", groupId).param("limit", limit)
                .query((rs, n) -> new VibeTagCount(rs.getString("tag"), rs.getInt("uses"))).list();
    }

    public void hide(UUID id, UUID moderatorId) {
        jdbc.sql("UPDATE reviews SET hidden = true, moderated_by = :mod, moderated_at = now() WHERE id = :id")
                .param("id", id).param("mod", moderatorId).update();
    }

    public void report(UUID reviewId, UUID reporterId, String reason) {
        jdbc.sql("""
                        INSERT INTO review_reports (id, review_id, reporter_user_id, reason)
                        VALUES (:id, :reviewId, :reporterId, :reason)
                        ON CONFLICT (review_id, reporter_user_id) DO NOTHING
                        """)
                .param("id", UUID.randomUUID()).param("reviewId", reviewId)
                .param("reporterId", reporterId).param("reason", reason).update();
    }

    public void attachPhoto(UUID reviewId, UUID assetId) {
        jdbc.sql("UPDATE image_assets SET review_id = :reviewId WHERE id = :id")
                .param("reviewId", reviewId).param("id", assetId).update();
    }

    public void detachPhotos(UUID reviewId) {
        jdbc.sql("UPDATE image_assets SET review_id = NULL WHERE review_id = :reviewId")
                .param("reviewId", reviewId).update();
    }

    public int photoCount(UUID reviewId) {
        Integer count = jdbc.sql("SELECT count(*) FROM image_assets WHERE review_id = :reviewId")
                .param("reviewId", reviewId).query(Integer.class).single();
        return count == null ? 0 : count;
    }

    private ReviewRecord map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        java.sql.Array array = rs.getArray("photo_ids");
        List<UUID> photos = array == null ? List.of() : java.util.Arrays.stream((Object[]) array.getArray())
                .map(value -> (UUID) value).toList();
        return new ReviewRecord(rs.getObject("id", UUID.class), rs.getObject("occurrence_id", UUID.class),
                rs.getObject("group_id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getInt("overall_rating"), rs.getInt("atmosphere_rating"), rs.getInt("organization_rating"),
                rs.getString("feedback"), rs.getString("tags"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(), rs.getTimestamp("edited_until").toInstant(),
                rs.getBoolean("hidden"), rs.getString("author_name"),
                rs.getObject("author_photo", UUID.class), photos);
    }

    public record ReviewRecord(UUID id, UUID occurrenceId, UUID groupId, UUID userId, int overallRating,
                               int atmosphereRating, int organizationRating, String feedback, String vibeTagsJson,
                               Instant createdAt, Instant updatedAt, Instant editedUntil, boolean hidden,
                               String authorName, UUID authorPhotoAssetId, List<UUID> photoAssetIds) {
    }

    public record ReviewSummary(int count, double avgOverall, double avgAtmosphere, double avgOrganization) {
    }

    public record VibeTagCount(String tag, int uses) {
    }
}
