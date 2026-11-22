package com.kinship.engagement;

import com.fasterxml.jackson.databind.JsonNode;
import com.kinship.support.TestOnboarding;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"app.seed.enabled=true", "app.upload-dir=./target/test-uploads"})
class EngagementIT {

    private static final byte[] ONE_PIXEL_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(DockerImageName.parse("postgis/postgis:16-3.4")
            .asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("kinship").withUsername("kinship").withPassword("kinship");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("app.jwt.secret", () -> "integration-secret-integration-secret-1234");
    }

    @Autowired
    private TestRestTemplate rest;
    @Autowired
    private JdbcTemplate jdbc;

    // ---------------------------------------------------------------- onboarding

    @Test
    void onboardingIsEnforcedResumableAndIdempotent() {
        String token = register();
        HttpHeaders headers = headers(token);

        ResponseEntity<JsonNode> blocked = rest.exchange("/v1/activities?lat=52.52&lng=13.405",
                HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(blocked.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(code(blocked)).isEqualTo("ONBOARDING_REQUIRED");

        // Profile endpoints stay open so progress can be saved across sessions.
        Map<String, Object> step1 = new LinkedHashMap<>();
        step1.put("display_name", "Resume Tester");
        step1.put("onboarding_step", 1);
        ResponseEntity<JsonNode> saved = patchProfile(token, step1);
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(saved.getBody().path("onboarding_step").asInt()).isEqualTo(1);
        assertThat(saved.getBody().path("onboarding_completed").asBoolean()).isFalse();

        // A client cannot claim completion without the required fields.
        Map<String, Object> forced = new LinkedHashMap<>();
        forced.put("onboarding_completed", true);
        ResponseEntity<JsonNode> rejected = patchProfile(token, forced);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code(rejected)).isEqualTo("ONBOARDING_INCOMPLETE");

        TestOnboarding.complete(rest, token);
        ResponseEntity<JsonNode> me = rest.exchange("/v1/users/me", HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
        assertThat(me.getBody().path("onboarding_completed").asBoolean()).isTrue();
        assertThat(me.getBody().path("onboarding_step").asInt()).isEqualTo(4);

        ResponseEntity<JsonNode> discovery = rest.exchange("/v1/activities?lat=52.52&lng=13.405",
                HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
        assertThat(discovery.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ------------------------------------------------------------- join approval

    @Test
    void joinApprovalEnforcesRulesCapacityAndPrivacy() {
        String owner = fullyOnboarded();
        String applicant = fullyOnboarded();
        String second = fullyOnboarded();
        String outsider = fullyOnboarded();

        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("workplace", "Secret Labs");
        profile.put("profession", "Engineer");
        profile.put("workplace_shared", false);
        assertThat(patchProfile(applicant, profile).getStatusCode()).isEqualTo(HttpStatus.OK);

        String groupId = createGroup(owner, "Approval Circle", 2, "APPROVAL");

        // Open joining still works when approval is off.
        String openGroup = createGroup(owner, "Open Circle", 6, "OPEN");
        ResponseEntity<JsonNode> joined = rest.exchange("/v1/groups/" + openGroup + "/join", HttpMethod.POST,
                new HttpEntity<>(headers(applicant)), JsonNode.class);
        assertThat(joined.getBody().path("status").asText()).isEqualTo("ACTIVE");

        // Approval groups reject the immediate-join endpoint.
        ResponseEntity<JsonNode> immediate = rest.exchange("/v1/groups/" + groupId + "/join", HttpMethod.POST,
                new HttpEntity<>(headers(applicant)), JsonNode.class);
        assertThat(immediate.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code(immediate)).isEqualTo("APPROVAL_REQUIRED");

        // Blank reasons and missing requests are rejected.
        ResponseEntity<JsonNode> blank = requestJoin(applicant, groupId, "", false);
        assertThat(blank.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<JsonNode> created = requestJoin(applicant, groupId, "I love small circles", true);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        String requestId = created.getBody().path("request_id").asText();

        ResponseEntity<JsonNode> duplicate = requestJoin(applicant, groupId, "Again please", false);
        assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(duplicate)).isEqualTo("ALREADY_MEMBER");

        // Only owners can see or decide requests.
        assertThat(rest.exchange("/v1/groups/" + groupId + "/join-requests", HttpMethod.GET,
                new HttpEntity<>(headers(outsider)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(rest.exchange("/v1/groups/join-requests/" + requestId + "/approve", HttpMethod.POST,
                new HttpEntity<>(headers(outsider)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<JsonNode> listed = rest.exchange("/v1/groups/" + groupId + "/join-requests", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), JsonNode.class);
        assertThat(listed.getBody()).hasSize(1);
        JsonNode card = listed.getBody().get(0);
        assertThat(card.path("reason").asText()).isEqualTo("I love small circles");
        assertThat(card.path("display_name").asText()).isNotBlank();
        assertThat(card.path("availability")).isNotEmpty();
        // Workplace consent was not given, so the admin must never see it.
        assertThat(card.path("workplace").isNull()).isTrue();
        assertThat(card.path("profession").asText()).isEqualTo("Engineer");

        ResponseEntity<JsonNode> approved = rest.exchange("/v1/groups/join-requests/" + requestId + "/approve",
                HttpMethod.POST, new HttpEntity<>(headers(owner)), JsonNode.class);
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<JsonNode> detail = rest.exchange("/v1/groups/" + groupId, HttpMethod.GET,
                new HttpEntity<>(headers(applicant)), JsonNode.class);
        assertThat(detail.getBody().path("group").path("my_status").asText()).isEqualTo("ACTIVE");

        // Applicant is notified, and a second decision is refused.
        ResponseEntity<JsonNode> notifications = rest.exchange("/v1/notifications", HttpMethod.GET,
                new HttpEntity<>(headers(applicant)), JsonNode.class);
        assertThat(notificationTypes(notifications)).contains("JOIN_REQUEST_APPROVED");
        ResponseEntity<JsonNode> redecide = rest.exchange("/v1/groups/join-requests/" + requestId + "/approve",
                HttpMethod.POST, new HttpEntity<>(headers(owner)), JsonNode.class);
        assertThat(redecide.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // Capacity is respected: the group holds the owner plus one member.
        assertThat(requestJoin(second, groupId, "Room for me?", false).getStatusCode()).isEqualTo(HttpStatus.OK);
        String secondRequest = rest.exchange("/v1/groups/" + groupId + "/join-requests", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), JsonNode.class).getBody().get(0).path("request_id").asText();
        ResponseEntity<JsonNode> full = rest.exchange("/v1/groups/join-requests/" + secondRequest + "/approve",
                HttpMethod.POST, new HttpEntity<>(headers(owner)), JsonNode.class);
        assertThat(full.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(full)).isEqualTo("GROUP_FULL");
        assertThat(jdbc.queryForObject(
                "SELECT status FROM group_members WHERE group_id = ?::uuid AND user_id = (SELECT id FROM users WHERE email = ?)",
                String.class, groupId, emailOf(second))).isEqualTo("PENDING");

        // Rejection is recorded, notifies the applicant and starts a cooldown.
        ResponseEntity<JsonNode> rejected = rest.exchange("/v1/groups/join-requests/" + secondRequest + "/reject",
                HttpMethod.POST, new HttpEntity<>(Map.of("reason", "At capacity"), headers(owner)), JsonNode.class);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("SELECT status FROM group_join_requests WHERE id = ?::uuid",
                String.class, secondRequest)).isEqualTo("REJECTED");
        ResponseEntity<JsonNode> cooldown = requestJoin(second, groupId, "Try again", false);
        assertThat(cooldown.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(cooldown)).isEqualTo("REAPPLICATION_COOLDOWN");
    }

    @Test
    void concurrentApprovalsAdmitExactlyOneMember() throws Exception {
        String owner = fullyOnboarded();
        String applicant = fullyOnboarded();
        String groupId = createGroup(owner, "Race Circle", 6, "APPROVAL");
        String requestId = requestJoin(applicant, groupId, "Pick me", false).getBody().path("request_id").asText();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> jobs = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            jobs.add(() -> {
                start.await();
                return rest.exchange("/v1/groups/join-requests/" + requestId + "/approve", HttpMethod.POST,
                        new HttpEntity<>(headers(owner)), JsonNode.class).getStatusCode().value();
            });
        }
        List<Future<Integer>> results = new ArrayList<>();
        for (Callable<Integer> job : jobs) {
            results.add(pool.submit(job));
        }
        start.countDown();
        List<Integer> codes = new ArrayList<>();
        for (Future<Integer> result : results) {
            codes.add(result.get());
        }
        pool.shutdownNow();

        assertThat(codes).containsExactlyInAnyOrder(200, 409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM group_members WHERE group_id = ?::uuid AND status = 'ACTIVE'",
                Integer.class, groupId)).isEqualTo(2);
    }

    @Test
    void switchingToOpenMembershipResolvesPendingRequests() {
        String owner = fullyOnboarded();
        String applicant = fullyOnboarded();
        String groupId = createGroup(owner, "Policy Switch", 6, "APPROVAL");
        requestJoin(applicant, groupId, "Waiting", false);

        ResponseEntity<JsonNode> updated = rest.exchange("/v1/groups/" + groupId, HttpMethod.PATCH,
                new HttpEntity<>(Map.of("join_policy", "OPEN"), headers(owner)), JsonNode.class);
        assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updated.getBody().path("join_policy").asText()).isEqualTo("OPEN");
        assertThat(jdbc.queryForObject("SELECT status FROM group_members WHERE group_id = ?::uuid AND user_id = (SELECT id FROM users WHERE email = ?)",
                String.class, groupId, emailOf(applicant))).isEqualTo("ACTIVE");
    }

    // ------------------------------------------------------------- notifications

    @Test
    void chatNotificationsBatchAndStayAuthorized() {
        String owner = fullyOnboarded();
        String member = fullyOnboarded();
        String groupId = createGroup(owner, "Chatty Circle", 6, "OPEN");
        assertThat(rest.exchange("/v1/groups/" + groupId + "/join", HttpMethod.POST,
                new HttpEntity<>(headers(member)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        // Clear the join notification so the unread count reflects chat batching only.
        rest.exchange("/v1/notifications/read-all", HttpMethod.POST, new HttpEntity<>(headers(owner)), JsonNode.class);

        for (int i = 1; i <= 3; i++) {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("body", "hello number " + i);
            message.put("client_msg_id", UUID.randomUUID().toString());
            ResponseEntity<JsonNode> sent = rest.exchange("/v1/groups/" + groupId + "/messages", HttpMethod.POST,
                    new HttpEntity<>(message, headers(member)), JsonNode.class);
            assertThat(sent.getStatusCode().is2xxSuccessful()).isTrue();
        }

        ResponseEntity<JsonNode> ownerFeed = rest.exchange("/v1/notifications", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), JsonNode.class);
        long chatRows = chatNotifications(ownerFeed);
        assertThat(chatRows).isEqualTo(1);
        assertThat(ownerFeed.getBody().path("unread_count").asInt()).isEqualTo(1);

        // The sender is never notified about their own message.
        ResponseEntity<JsonNode> memberFeed = rest.exchange("/v1/notifications", HttpMethod.GET,
                new HttpEntity<>(headers(member)), JsonNode.class);
        assertThat(chatNotifications(memberFeed)).isZero();

        String notificationId = firstNotificationId(ownerFeed);
        // Another user cannot mark someone else's notification read.
        rest.exchange("/v1/notifications/" + notificationId + "/read", HttpMethod.PATCH,
                new HttpEntity<>(headers(member)), JsonNode.class);
        assertThat(rest.exchange("/v1/notifications?limit=1", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), JsonNode.class).getBody().path("unread_count").asInt()).isEqualTo(1);

        rest.exchange("/v1/notifications/read-all", HttpMethod.POST,
                new HttpEntity<>(headers(owner)), JsonNode.class);
        assertThat(rest.exchange("/v1/notifications?limit=1", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), JsonNode.class).getBody().path("unread_count").asInt()).isZero();
    }

    // ------------------------------------------------------------------- reviews

    @Test
    void reviewsRequireAttendanceAndSupportModeration() {
        String owner = fullyOnboarded();
        String attendee = fullyOnboarded();
        String outsider = fullyOnboarded();
        String groupId = createGroup(owner, "Review Circle", 6, "OPEN");
        assertThat(rest.exchange("/v1/groups/" + groupId + "/join", HttpMethod.POST,
                new HttpEntity<>(headers(attendee)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        String occurrenceId = createOccurrence(owner, groupId);
        Map<String, Object> rsvp = Map.of("status", "GOING");
        assertThat(rest.exchange("/v1/events/" + occurrenceId + "/rsvp", HttpMethod.POST,
                new HttpEntity<>(rsvp, headers(attendee)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        // Move the occurrence into the past so reviews open.
        jdbc.update("UPDATE events SET start_time = now() - interval '2 hours', end_time = now() - interval '1 hour' WHERE id = ?::uuid",
                occurrenceId);

        Map<String, Object> review = new LinkedHashMap<>();
        review.put("overall_rating", 5);
        review.put("atmosphere_rating", 4);
        review.put("organization_rating", 5);
        review.put("feedback", "Warm and well run");
        review.put("vibe_tags", List.of("Friendly", "Well-organized"));

        ResponseEntity<JsonNode> created = rest.exchange("/v1/events/" + occurrenceId + "/reviews", HttpMethod.POST,
                new HttpEntity<>(review, headers(attendee)), JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(created.getBody().path("author_name").asText()).isNotBlank();

        // A second submission edits the same review instead of duplicating it.
        review.put("overall_rating", 4);
        assertThat(rest.exchange("/v1/events/" + occurrenceId + "/reviews", HttpMethod.POST,
                new HttpEntity<>(review, headers(attendee)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reviews WHERE occurrence_id = ?::uuid",
                Integer.class, occurrenceId)).isEqualTo(1);

        // Non-attendees cannot review, and unknown tags are rejected.
        ResponseEntity<JsonNode> forbidden = rest.exchange("/v1/events/" + occurrenceId + "/reviews", HttpMethod.POST,
                new HttpEntity<>(review, headers(outsider)), JsonNode.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        Map<String, Object> badTag = new LinkedHashMap<>(review);
        badTag.put("vibe_tags", List.of("Chaotic"));
        assertThat(rest.exchange("/v1/events/" + occurrenceId + "/reviews", HttpMethod.POST,
                new HttpEntity<>(badTag, headers(attendee)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<JsonNode> summary = rest.exchange("/v1/groups/" + groupId + "/reviews", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), JsonNode.class);
        assertThat(summary.getBody().path("count").asInt()).isEqualTo(1);
        assertThat(summary.getBody().path("avg_overall").asDouble()).isEqualTo(4.0);
        assertThat(summary.getBody().path("top_vibe_tags").get(0).path("tag").asText()).isNotBlank();

        // Owners can hide a review; it then disappears from the summary.
        assertThat(rest.exchange("/v1/reviews/" + created.getBody().path("id").asText() + "/hide", HttpMethod.POST,
                new HttpEntity<>(headers(owner)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<JsonNode> afterHide = rest.exchange("/v1/groups/" + groupId + "/reviews", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), JsonNode.class);
        assertThat(afterHide.getBody().path("count").asInt()).isZero();
        assertThat(afterHide.getBody().path("avg_overall").isNull()).isTrue();

        // The edit window closes after seven days.
        jdbc.update("UPDATE reviews SET edited_until = now() - interval '1 minute' WHERE occurrence_id = ?::uuid",
                occurrenceId);
        ResponseEntity<JsonNode> late = rest.exchange("/v1/events/" + occurrenceId + "/reviews", HttpMethod.POST,
                new HttpEntity<>(review, headers(attendee)), JsonNode.class);
        assertThat(late.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(code(late)).isEqualTo("EDIT_WINDOW_CLOSED");
    }

    // -------------------------------------------------------------------- images

    @Test
    void imagesAreValidatedSignedAndOwnershipChecked() {
        String owner = fullyOnboarded();
        String stranger = fullyOnboarded();
        String groupId = createGroup(owner, "Banner Circle", 6, "OPEN");

        ResponseEntity<JsonNode> uploaded = upload(owner, "PROFILE", null, ONE_PIXEL_PNG, "avatar.png");
        assertThat(uploaded.getStatusCode()).isEqualTo(HttpStatus.OK);
        String imageId = uploaded.getBody().path("image_id").asText();
        String url = uploaded.getBody().path("url").asText();
        assertThat(url).contains("sig=");

        // Signed URLs load in an img tag without a bearer token.
        ResponseEntity<byte[]> anonymous = rest.exchange(url, HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), byte[].class);
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(anonymous.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        ResponseEntity<byte[]> unsigned = rest.exchange("/v1/images/" + imageId, HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), byte[].class);
        assertThat(unsigned.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Content sniffing beats a lying filename/content type.
        ResponseEntity<JsonNode> fake = upload(owner, "PROFILE", null,
                "<html><script>alert(1)</script></html>".getBytes(), "avatar.png");
        assertThat(fake.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(code(fake)).isEqualTo("INVALID_FILE_TYPE");

        // Only the group owner may set a banner.
        ResponseEntity<JsonNode> notOwner = upload(stranger, "GROUP_BANNER", groupId, ONE_PIXEL_PNG, "banner.png");
        assertThat(notOwner.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        ResponseEntity<JsonNode> banner = upload(owner, "GROUP_BANNER", groupId, ONE_PIXEL_PNG, "banner.png");
        assertThat(banner.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Ownership gates deletion.
        assertThat(rest.exchange("/v1/images/" + imageId, HttpMethod.DELETE,
                new HttpEntity<>(headers(stranger)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(rest.exchange("/v1/images/" + imageId, HttpMethod.DELETE,
                new HttpEntity<>(headers(owner)), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.exchange(url, HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), byte[].class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ------------------------------------------------------------------ helpers

    private String register() {
        ResponseEntity<JsonNode> response = rest.postForEntity("/v1/auth/register",
                Map.of("email", "p7-" + UUID.randomUUID() + "@example.com", "password", "Demo12345!",
                        "display_name", "P7 Tester", "timezone", "Europe/Berlin"), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().path("access_token").asText();
    }

    private String fullyOnboarded() {
        return TestOnboarding.complete(rest, register());
    }

    private ResponseEntity<JsonNode> patchProfile(String token, Map<String, Object> body) {
        HttpHeaders headers = headers(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/v1/users/me", HttpMethod.PATCH, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private String createGroup(String token, String name, int maxMembers, String joinPolicy) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name + " " + UUID.randomUUID().toString().substring(0, 6));
        body.put("category", "Social");
        body.put("location", Map.of("lat", 52.52, "lng", 13.405));
        body.put("max_members", maxMembers);
        body.put("visibility", "public");
        body.put("join_policy", joinPolicy);
        ResponseEntity<JsonNode> response = rest.exchange("/v1/groups", HttpMethod.POST,
                new HttpEntity<>(body, headers(token)), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().path("group").path("group_id").asText();
    }

    private String createOccurrence(String token, String groupId) {
        Map<String, Object> recurrence = new LinkedHashMap<>();
        recurrence.put("freq", "WEEKLY");
        recurrence.put("interval", 1);
        recurrence.put("start_time", "18:00");
        recurrence.put("starts_on", LocalDate.now(ZoneId.of("Europe/Berlin")).toString());
        recurrence.put("byday", List.of("THU"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", "Review Session");
        body.put("timezone", "Europe/Berlin");
        body.put("recurrence", recurrence);
        ResponseEntity<JsonNode> response = rest.exchange("/v1/groups/" + groupId + "/events", HttpMethod.POST,
                new HttpEntity<>(body, headers(token)), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody().path("occurrences").get(0).path("event_id").asText();
    }

    private ResponseEntity<JsonNode> requestJoin(String token, String groupId, String reason, boolean shareWorkplace) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reason", reason);
        body.put("share_workplace", shareWorkplace);
        return rest.exchange("/v1/groups/" + groupId + "/join-requests", HttpMethod.POST,
                new HttpEntity<>(body, headers(token)), JsonNode.class);
    }

    private ResponseEntity<JsonNode> upload(String token, String type, String groupId, byte[] bytes, String filename) {
        HttpHeaders headers = headers(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        parts.add("file", new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
        String query = "?type=" + type + (groupId == null ? "" : "&groupId=" + groupId);
        return rest.exchange("/v1/images" + query, HttpMethod.POST, new HttpEntity<>(parts, headers), JsonNode.class);
    }

    private HttpHeaders headers(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    private String code(ResponseEntity<JsonNode> response) {
        return response.getBody() == null ? null : response.getBody().path("error").path("code").asText();
    }

    private String emailOf(String token) {
        return rest.exchange("/v1/users/me", HttpMethod.GET, new HttpEntity<>(headers(token)), JsonNode.class)
                .getBody().path("email").asText();
    }

    private List<String> notificationTypes(ResponseEntity<JsonNode> response) {
        List<String> types = new ArrayList<>();
        response.getBody().path("items").forEach(item -> types.add(item.path("type").asText()));
        return types;
    }

    private long chatNotifications(ResponseEntity<JsonNode> response) {
        long count = 0;
        for (JsonNode item : response.getBody().path("items")) {
            if ("NEW_MESSAGE".equals(item.path("type").asText())) {
                count++;
            }
        }
        return count;
    }

    private String firstNotificationId(ResponseEntity<JsonNode> response) {
        return response.getBody().path("items").get(0).path("id").asText();
    }
}
