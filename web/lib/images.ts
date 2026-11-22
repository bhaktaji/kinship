import { API_BASE } from "./api";

export interface UploadedImage {
  image_id: string;
  url: string;
  thumb_url: string;
  width?: number | null;
  height?: number | null;
}

export type ImageType = "PROFILE" | "GROUP_BANNER" | "REVIEW";

/**
 * Uploads through the API's multipart endpoint. The response carries a signed
 * path, which an img tag can load without an Authorization header.
 */
export async function uploadImage(
  token: string | null,
  file: File,
  type: ImageType,
  options: { groupId?: string; reviewId?: string } = {},
): Promise<UploadedImage> {
  const params = new URLSearchParams({ type });
  if (options.groupId) params.set("groupId", options.groupId);
  if (options.reviewId) params.set("reviewId", options.reviewId);
  const body = new FormData();
  body.append("file", file);
  const response = await fetch(API_BASE + "/v1/images?" + params.toString(), {
    method: "POST",
    headers: token ? { Authorization: "Bearer " + token } : undefined,
    body,
    credentials: "include",
  });
  if (!response.ok) {
    let message = "Could not upload the image.";
    try {
      const parsed = (await response.json()) as { error?: { message?: string } };
      message = parsed.error?.message ?? message;
    } catch {
      // Non-JSON error.
    }
    throw new Error(message);
  }
  return (await response.json()) as UploadedImage;
}

/** Absolute URL for a signed image path returned by the API. */
export function imageUrl(path?: string | null): string | undefined {
  if (!path) return undefined;
  if (path.startsWith("http")) return path;
  return API_BASE + path;
}
