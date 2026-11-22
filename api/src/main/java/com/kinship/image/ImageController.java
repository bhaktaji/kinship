package com.kinship.image;

import com.kinship.common.api.ApiException;
import com.kinship.common.security.UserPrincipal;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/v1/images")
public class ImageController {
    private final ImageService service;
    private final ImageUrlSigner signer;

    public ImageController(ImageService service, ImageUrlSigner signer) {
        this.service = service;
        this.signer = signer;
    }

    @PostMapping
    public Map<String, Object> upload(@AuthenticationPrincipal UserPrincipal principal,
                                      @RequestParam String type,
                                      @RequestParam(required = false) UUID groupId,
                                      @RequestParam(required = false) UUID reviewId,
                                      @RequestParam("file") MultipartFile file) {
        ImageService.Uploaded uploaded = service.upload(require(principal).id(), type, groupId, reviewId, file);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("image_id", uploaded.imageId());
        body.put("url", uploaded.url());
        body.put("thumb_url", uploaded.thumbUrl());
        body.put("width", uploaded.width());
        body.put("height", uploaded.height());
        return body;
    }

    /**
     * Serves an image either through a short-lived signature (used by img tags)
     * or a bearer token. Unsigned requests without a session are rejected.
     */
    @GetMapping("/{id}")
    public ResponseEntity<byte[]> get(@AuthenticationPrincipal UserPrincipal principal,
                                      @PathVariable UUID id,
                                      @RequestParam(required = false) String variant,
                                      @RequestParam(required = false) Long exp,
                                      @RequestParam(required = false) String sig) {
        boolean signed = signer.verify(id, variant, exp, sig);
        if (!signed) {
            require(principal);
        }
        boolean thumb = "thumb".equals(variant);
        ImageRepository.ImageRecord meta = service.metadata(id);
        byte[] bytes = service.readBytes(id, thumb);
        String contentType = service.contentType(meta, thumb);
        CacheControl cache = signed
                ? CacheControl.maxAge(Duration.ofDays(1)).cachePrivate()
                : CacheControl.maxAge(Duration.ofMinutes(5)).cachePrivate();
        return ResponseEntity.ok()
                .cacheControl(cache)
                .header(HttpHeaders.VARY, "Authorization")
                .contentType(MediaType.parseMediaType(contentType))
                .body(bytes);
    }

    @DeleteMapping("/{id}")
    public void delete(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        service.delete(require(principal).id(), id);
    }

    private UserPrincipal require(UserPrincipal principal) {
        if (principal == null) {
            throw ApiException.unauthorized("UNAUTHENTICATED", "Authentication required");
        }
        return principal;
    }
}
