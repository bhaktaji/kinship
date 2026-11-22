package com.kinship.image;

import com.kinship.common.api.ApiException;
import com.kinship.group.GroupService;
import com.kinship.review.ReviewRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.UUID;

@Service
public class ImageService {
    private static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final int MAX_IMAGES_PER_USER = 100;
    private static final int THUMB_WIDTH = 480;

    private final ImageRepository repo;
    private final GroupService groups;
    private final ReviewRepository reviews;
    private final ImageUrlSigner signer;
    private final Path root;

    public ImageService(ImageRepository repo, GroupService groups, ReviewRepository reviews,
                        ImageUrlSigner signer,
                        @Value("${app.upload-dir:./uploads}") String uploadDir) {
        this.repo = repo;
        this.groups = groups;
        this.reviews = reviews;
        this.signer = signer;
        this.root = Paths.get(uploadDir).toAbsolutePath().normalize();
    }

    @Transactional
    public Uploaded upload(UUID userId, String imageType, UUID groupId, UUID reviewId, MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_ERROR", "file is required");
        }
        if (file.getSize() > MAX_BYTES) {
            throw ApiException.badRequest("FILE_TOO_LARGE", "image must be <= 5MB");
        }
        if (!List.of("PROFILE", "GROUP_BANNER", "REVIEW").contains(imageType)) {
            throw ApiException.badRequest("VALIDATION_ERROR", "invalid image type");
        }
        if (repo.countByOwner(userId) >= MAX_IMAGES_PER_USER) {
            throw ApiException.conflict("UPLOAD_LIMIT", "Delete an older image before uploading more");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest("VALIDATION_ERROR", "file could not be read");
        }
        String contentType = sniff(bytes);
        if (contentType == null) {
            throw ApiException.badRequest("INVALID_FILE_TYPE", "only JPEG, PNG, WebP or GIF images are allowed");
        }
        BufferedImage decoded = decode(bytes);
        if (decoded == null && !"image/webp".equals(contentType)) {
            throw ApiException.badRequest("INVALID_FILE_TYPE", "file is not a valid image");
        }
        authorizeTarget(userId, imageType, groupId, reviewId);

        UUID id = UUID.randomUUID();
        String storageKey = id + "." + extension(contentType);
        String thumbKey = null;
        try {
            Files.createDirectories(root);
            Files.write(root.resolve(storageKey), bytes);
            if (decoded != null) {
                thumbKey = id + "-thumb.jpg";
                writeThumbnail(decoded, root.resolve(thumbKey));
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to store image", e);
        }
        Integer width = decoded == null ? null : decoded.getWidth();
        Integer height = decoded == null ? null : decoded.getHeight();
        repo.insert(id, userId, imageType, groupId, reviewId, storageKey, thumbKey, contentType,
                bytes.length, width, height);
        if ("REVIEW".equals(imageType) && reviewId != null) {
            reviews.attachPhoto(reviewId, id);
        }
        return new Uploaded(id, signer.path(id, null), signer.path(id, "thumb"), width, height);
    }

    @Transactional(readOnly = true)
    public ImageRepository.ImageRecord metadata(UUID id) {
        return repo.findById(id).orElseThrow(() -> ApiException.notFound("NOT_FOUND", "Image not found"));
    }

    public byte[] readBytes(UUID id, boolean thumb) {
        ImageRepository.ImageRecord meta = metadata(id);
        String key = thumb && meta.thumbKey() != null ? meta.thumbKey() : meta.storageKey();
        try {
            return Files.readAllBytes(root.resolve(key));
        } catch (IOException e) {
            throw ApiException.notFound("NOT_FOUND", "Image bytes not found");
        }
    }

    public String contentType(ImageRepository.ImageRecord meta, boolean thumb) {
        return thumb && meta.thumbKey() != null ? "image/jpeg" : meta.contentType();
    }

    @Transactional
    public void delete(UUID userId, UUID id) {
        ImageRepository.ImageRecord meta = repo.findById(id)
                .orElseThrow(() -> ApiException.notFound("NOT_FOUND", "Image not found"));
        if (!meta.ownerUserId().equals(userId)) {
            throw ApiException.forbidden("FORBIDDEN", "Not the image owner");
        }
        deleteQuietly(meta.storageKey());
        if (meta.thumbKey() != null) {
            deleteQuietly(meta.thumbKey());
        }
        repo.delete(id);
    }

    private void deleteQuietly(String key) {
        try {
            Files.deleteIfExists(root.resolve(key));
        } catch (IOException ignored) {
            // The row is gone; an orphaned file is harmless.
        }
    }

    private void authorizeTarget(UUID userId, String imageType, UUID groupId, UUID reviewId) {
        switch (imageType) {
            case "PROFILE" -> {
                if (groupId != null || reviewId != null) {
                    throw ApiException.badRequest("VALIDATION_ERROR", "profile images are not attached to a group");
                }
            }
            case "GROUP_BANNER" -> {
                if (groupId == null) {
                    throw ApiException.badRequest("VALIDATION_ERROR", "groupId is required for a banner");
                }
                groups.requireOwner(userId, groupId);
            }
            case "REVIEW" -> {
                if (reviewId != null) {
                    reviews.findOwned(reviewId, userId)
                            .orElseThrow(() -> ApiException.forbidden("FORBIDDEN", "Not the review author"));
                }
            }
            default -> throw ApiException.badRequest("VALIDATION_ERROR", "invalid image type");
        }
    }

    private String sniff(byte[] bytes) {
        if (bytes.length < 12) {
            return null;
        }
        if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if ((bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G'
                && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A) {
            return "image/png";
        }
        if (bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8') {
            return "image/gif";
        }
        if (bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private BufferedImage decode(byte[] bytes) {
        try (InputStream in = new java.io.ByteArrayInputStream(bytes)) {
            return ImageIO.read(in);
        } catch (IOException e) {
            return null;
        }
    }

    private void writeThumbnail(BufferedImage source, Path target) throws IOException {
        int width = Math.min(THUMB_WIDTH, source.getWidth());
        int height = Math.max(1, (int) Math.round(source.getHeight() * (width / (double) source.getWidth())));
        BufferedImage thumb = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = thumb.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        ImageIO.write(thumb, "jpg", target.toFile());
    }

    private String extension(String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> "jpg";
            case "image/png" -> "png";
            case "image/webp" -> "webp";
            case "image/gif" -> "gif";
            default -> "bin";
        };
    }

    public record Uploaded(UUID imageId, String url, String thumbUrl, Integer width, Integer height) {
    }
}
