package com.kinship.image;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Short-lived signed image URLs. Browsers cannot attach an Authorization header
 * to an img tag, and public buckets would leak private photos, so each URL
 * carries an expiry and an HMAC over the asset and variant.
 */
@Component
public class ImageUrlSigner {

    private static final long TTL_SECONDS = 3600;

    private final byte[] secret;

    public ImageUrlSigner(@Value("${app.jwt.secret}") String secret) {
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    public String path(UUID id, String variant) {
        long exp = Instant.now().getEpochSecond() + TTL_SECONDS;
        String sig = sign(id, variant, exp);
        String suffix = variant == null ? "" : "&variant=" + variant;
        return "/v1/images/" + id + "?exp=" + exp + "&sig=" + sig + suffix;
    }

    public boolean verify(UUID id, String variant, Long exp, String sig) {
        if (exp == null || sig == null || exp < Instant.now().getEpochSecond()) {
            return false;
        }
        return MessageDigest.isEqual(sign(id, variant, exp).getBytes(StandardCharsets.UTF_8),
                sig.getBytes(StandardCharsets.UTF_8));
    }

    private String sign(UUID id, String variant, long exp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            String payload = id + "|" + (variant == null ? "" : variant) + "|" + exp;
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to sign image URL", e);
        }
    }
}
