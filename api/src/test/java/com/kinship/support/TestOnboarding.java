package com.kinship.support;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Completes onboarding through the public API so gated endpoints stay usable in tests. */
public final class TestOnboarding {

    private TestOnboarding() {
    }

    public static String complete(TestRestTemplate rest, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<JsonNode> interests = rest.exchange("/v1/interests", HttpMethod.GET,
                new HttpEntity<>(headers), JsonNode.class);
        if (!interests.getStatusCode().is2xxSuccessful() || interests.getBody() == null
                || interests.getBody().path("items").isEmpty()) {
            throw new IllegalStateException("No seeded interests available for onboarding");
        }
        int interestId = interests.getBody().path("items").get(0).path("id").asInt();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("display_name", "IT User");
        body.put("location", Map.of("lat", 52.52, "lng", 13.405));
        body.put("availability", List.of(Map.of("day_of_week", 4,
                "start_local", "18:00", "end_local", "21:00")));
        body.put("interests", List.of(Map.of("interest_id", interestId, "weight", 1)));
        body.put("hobbies", List.of("reading"));
        body.put("onboarding_completed", true);

        ResponseEntity<JsonNode> response = rest.exchange("/v1/users/me", HttpMethod.PATCH,
                new HttpEntity<>(body, headers), JsonNode.class);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new IllegalStateException("Onboarding failed: " + response.getStatusCode() + " " + response.getBody());
        }
        return token;
    }
}
