package com.kinship.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kinship.common.api.ApiException;
import com.kinship.event.EventRepository;
import com.kinship.event.dto.EventDtos.EventDetailResponse;
import com.kinship.group.GroupRepository;
import com.kinship.group.GroupService;
import com.kinship.image.ImageRepository;
import com.kinship.image.ImageUrlSigner;
import com.kinship.notification.NotificationService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ReviewService {
    private static final int MAX_PHOTOS = 4;
    private static final List<String> VIBE_TAGS = List.of(
            "Friendly", "Welcoming", "Beginner-friendly", "Energetic", "Relaxed", "Well-organized");

    private final ReviewRepository reviews;
    private final EventRepository events;
    private final NotificationService notifications;
    private final ImageRepository images;
    private final GroupService groups;
    private final ObjectMapper objectMapper;
    private final ImageUrlSigner signer;
    private final GroupRepository groupRows;

    public ReviewService(ReviewRepository reviews, EventRepository events, NotificationService notifications,
                         ImageRepository images, GroupService groups, ObjectMapper objectMapper,
                         ImageUrlSigner signer, GroupRepository groupRows) {
        this.reviews = reviews;
        this.events = events;
        this.notifications = notifications;
        this.images = images;
        this.groups = groups;
        this.objectMapper = objectMapper;
        this.signer = signer;
        this.groupRows = groupRows;
    }

    @Transactional
    public ReviewView submit(UUID userId, UUID occurrenceId, ReviewRequest request) {
        EventDetailResponse event = events.findEvent(occurrenceId, userId)
                .orElseThrow(() -> ApiException.notFound("NOT_FOUND", "Occurrence not found"));
        if (!"GOING".equals(event.myStatus())) {
            throw ApiException.forbidden("NOT_ATTENDEE", "Only verified attendees can review");
        }
        if (!event.endTime().isBefore(Instant.now())) {
            throw ApiException.conflict("OCCURRENCE_NOT_ENDED", "Reviews open after the event ends");
        }
        if (request.overallRating() < 1 || request.overallRating() > 5 ||
                request.atmosphereRating() < 1 || request.atmosphereRating() > 5 ||
                request.organizationRating() < 1 || request.organizationRating() > 5) {
            throw ApiException.badRequest("VALIDATION_ERROR", "ratings must be 1..5");
        }
        List<String> tags = validateTags(request.vibeTags());
        String tagsJson = writeTags(tags);
        var existing = reviews.findByOccurrenceAndUser(occurrenceId, userId);
        UUID reviewId;
        if (existing.isPresent()) {
            ReviewRepository.ReviewRecord r = existing.get();
            if (Instant.now().isAfter(r.editedUntil())) {
                throw ApiException.conflict("EDIT_WINDOW_CLOSED", "Review can no longer be edited");
            }
            reviews.update(r.id(), request.overallRating(), request.atmosphereRating(), request.organizationRating(),
                    request.feedback(), tagsJson);
            reviews.detachPhotos(r.id());
            reviewId = r.id();
        } else {
            try {
                reviewId = reviews.insert(occurrenceId, event.group().groupId(), userId, request.overallRating(),
                        request.atmosphereRating(), request.organizationRating(), request.feedback(), tagsJson,
                        Instant.now().plusSeconds(7L * 24 * 3600));
            } catch (DuplicateKeyException e) {
                // Two concurrent submissions: the unique index wins, the caller
                // gets a clear conflict instead of a 500.
                throw ApiException.conflict("REVIEW_EXISTS", "You already reviewed this occurrence");
            }
            // Tell the organiser, never the author about their own review.
            groupRows.findGroup(event.group().groupId())
                    .map(GroupRepository.GroupRow::createdBy)
                    .filter(ownerId -> !ownerId.equals(userId))
                    .ifPresent(ownerId -> notifications.notify(ownerId, "REVIEW_RECEIVED", "New review",
                            "A member reviewed " + event.title(), "GROUP", event.group().groupId()));
        }
        attachPhotos(reviewId, userId, request.photoAssetIds());
        return toView(reviews.findOwned(reviewId, userId).orElseThrow());
    }

    private List<String> validateTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        if (tags.size() > 6) {
            throw ApiException.badRequest("VALIDATION_ERROR", "at most six vibe tags");
        }
        for (String tag : tags) {
            if (!VIBE_TAGS.contains(tag)) {
                throw ApiException.badRequest("VALIDATION_ERROR", "Unknown vibe tag: " + tag);
            }
        }
        return tags.stream().distinct().toList();
    }

    private void attachPhotos(UUID reviewId, UUID userId, List<UUID> photoIds) {
        if (photoIds == null) {
            return;
        }
        if (photoIds.size() > MAX_PHOTOS) {
            throw ApiException.badRequest("VALIDATION_ERROR", "at most " + MAX_PHOTOS + " review photos");
        }
        for (UUID assetId : photoIds) {
            ImageRepository.ImageRecord asset = images.findById(assetId)
                    .orElseThrow(() -> ApiException.badRequest("VALIDATION_ERROR", "Unknown image"));
            if (!asset.ownerUserId().equals(userId)) {
                throw ApiException.forbidden("FORBIDDEN", "Not the image owner");
            }
            if (!"REVIEW".equals(asset.imageType())) {
                throw ApiException.badRequest("VALIDATION_ERROR", "Only REVIEW images can be attached");
            }
            if (asset.reviewId() != null && !asset.reviewId().equals(reviewId)) {
                throw ApiException.conflict("IMAGE_IN_USE", "Image already belongs to another review");
            }
            reviews.attachPhoto(reviewId, assetId);
        }
    }

    @Transactional(readOnly = true)
    public ReviewSummaryView summary(UUID userId, UUID groupId) {
        groups.requireVisible(userId, groupId);
        ReviewRepository.ReviewSummary s = reviews.summaryByGroup(groupId);
        List<ReviewView> recent = reviews.listByGroup(groupId, 10).stream().map(this::toView).toList();
        List<VibeTagCountView> tags = reviews.topVibeTags(groupId, 5).stream()
                .map(t -> new VibeTagCountView(t.tag(), t.uses())).toList();
        return new ReviewSummaryView(s.count(), s.count() == 0 ? null : s.avgOverall(),
                s.count() == 0 ? null : s.avgAtmosphere(), s.count() == 0 ? null : s.avgOrganization(),
                tags, recent);
    }

    @Transactional
    public void report(UUID userId, UUID reviewId, String reason) {
        ReviewRepository.ReviewRecord review = reviews.findVisible(reviewId)
                .orElseThrow(() -> ApiException.notFound("NOT_FOUND", "Review not found"));
        if (review.userId().equals(userId)) {
            throw ApiException.badRequest("VALIDATION_ERROR", "You cannot report your own review");
        }
        groups.requireVisible(userId, review.groupId());
        if (reason != null && reason.length() > 500) {
            throw ApiException.badRequest("VALIDATION_ERROR", "reason must be <= 500 characters");
        }
        reviews.report(reviewId, userId, reason == null || reason.isBlank() ? "inappropriate" : reason);
    }

    /** Group owners moderate reviews written about their group. */
    @Transactional
    public void hide(UUID userId, UUID reviewId) {
        ReviewRepository.ReviewRecord review = reviews.findVisible(reviewId)
                .orElseThrow(() -> ApiException.notFound("NOT_FOUND", "Review not found"));
        groups.requireOwner(userId, review.groupId());
        reviews.hide(reviewId, userId);
    }

    private ReviewView toView(ReviewRepository.ReviewRecord r) {
        return new ReviewView(r.id(), r.occurrenceId(), r.userId(), r.overallRating(), r.atmosphereRating(),
                r.organizationRating(), r.feedback(), readTags(r.vibeTagsJson()), r.createdAt(), r.updatedAt(),
                r.editedUntil(), r.authorName(), r.authorPhotoAssetId(),
                r.authorPhotoAssetId() == null ? null : signer.path(r.authorPhotoAssetId(), "thumb"),
                r.photoAssetIds(), r.photoAssetIds().stream().map(id -> signer.path(id, null)).toList());
    }

    private String writeTags(List<String> tags) {
        try {
            return objectMapper.writeValueAsString(tags);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<String> readTags(String json) {
        try {
            return objectMapper.readValue(json,
                    new com.fasterxml.jackson.core.type.TypeReference<List<String>>() { });
        } catch (Exception e) {
            return List.of();
        }
    }

    public record ReviewRequest(int overallRating, int atmosphereRating, int organizationRating, String feedback,
                                 List<String> vibeTags, List<UUID> photoAssetIds) {
    }

    public record ReviewView(UUID id, UUID occurrenceId, UUID userId, int overallRating, int atmosphereRating,
                             int organizationRating, String feedback, List<String> vibeTags, Instant createdAt,
                             Instant updatedAt, Instant editedUntil, String authorName, UUID authorPhotoAssetId,
                             String authorPhotoUrl, List<UUID> photoAssetIds, List<String> photoUrls) {
    }

    public record VibeTagCountView(String tag, int uses) {
    }

    public record ReviewSummaryView(int count, Double avgOverall, Double avgAtmosphere, Double avgOrganization,
                                    List<VibeTagCountView> topVibeTags, List<ReviewView> recent) {
    }
}
