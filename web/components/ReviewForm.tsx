"use client";

import { useState } from "react";
import { Alert } from "@/components/Alert";
import { Icon } from "@/components/Icon";
import { apiFetch } from "@/lib/api";
import { imageUrl, uploadImage } from "@/lib/images";

const VIBE_TAGS = [
  "Friendly",
  "Welcoming",
  "Beginner-friendly",
  "Energetic",
  "Relaxed",
  "Well-organized",
] as const;

const RATING_ROWS = [
  { key: "overall_rating", label: "Overall experience" },
  { key: "atmosphere_rating", label: "Group atmosphere" },
  { key: "organization_rating", label: "Activity organisation" },
] as const;

type RatingKey = (typeof RATING_ROWS)[number]["key"];

function StarRow({ label, value, onChange }: { label: string; value: number; onChange: (value: number) => void }) {
  return (
    <div className="flex items-center justify-between gap-3">
      <span className="text-small text-muted">{label}</span>
      <div className="flex items-center gap-1" role="radiogroup" aria-label={label}>
        {[1, 2, 3, 4, 5].map((star) => (
          <button
            key={star}
            type="button"
            role="radio"
            aria-checked={value === star}
            aria-label={`${star} out of 5`}
            className={`flex h-9 w-9 items-center justify-center rounded-full transition ${
              star <= value ? "text-gold" : "text-line hover:text-gold/60"
            }`}
            onClick={() => onChange(star)}
          >
            <Icon name="star" size={20} className={star <= value ? "fill-current" : ""} />
          </button>
        ))}
      </div>
    </div>
  );
}

export function ReviewForm({ token, occurrenceId }: { token: string | null; occurrenceId: string }) {
  const [overall, setOverall] = useState(0);
  const [atmosphere, setAtmosphere] = useState(0);
  const [organization, setOrganization] = useState(0);
  const [feedback, setFeedback] = useState("");
  const [tags, setTags] = useState<string[]>([]);
  const [photos, setPhotos] = useState<{ id: string; url: string }[]>([]);
  const [uploading, setUploading] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const values: Record<RatingKey, number> = {
    overall_rating: overall,
    atmosphere_rating: atmosphere,
    organization_rating: organization,
  };
  const setters: Record<RatingKey, (value: number) => void> = {
    overall_rating: setOverall,
    atmosphere_rating: setAtmosphere,
    organization_rating: setOrganization,
  };

  async function addPhotos(files: FileList | null) {
    if (!files || files.length === 0 || !token) return;
    const room = 4 - photos.length;
    const selected = Array.from(files).slice(0, Math.max(0, room));
    for (let index = 0; index < selected.length; index += 1) {
      setUploading(`${index + 1}/${selected.length}`);
      setError(null);
      try {
        const uploaded = await uploadImage(token, selected[index], "REVIEW");
        setPhotos((current) => [...current, { id: uploaded.image_id, url: uploaded.url }]);
      } catch (caught) {
        setError(caught instanceof Error ? caught.message : "Could not upload that photo.");
      }
    }
    setUploading(null);
  }

  function toggleTag(tag: string) {
    setTags((current) =>
      current.includes(tag) ? current.filter((value) => value !== tag) : [...current, tag],
    );
  }

  async function submit() {
    if (!token) return;
    if (overall < 1 || atmosphere < 1 || organization < 1) {
      setError("Choose a rating for all three questions.");
      return;
    }
    setSaving(true);
    setError(null);
    try {
      await apiFetch(
        "/v1/events/" + occurrenceId + "/reviews",
        {
          method: "POST",
          body: JSON.stringify({
            overall_rating: overall,
            atmosphere_rating: atmosphere,
            organization_rating: organization,
            feedback: feedback.trim() || undefined,
            vibe_tags: tags,
            photo_asset_ids: photos.map((photo) => photo.id),
          }),
        },
        token,
      );
      setNotice("Thanks — your review is saved. You can edit it for seven days.");
    } catch (caught) {
      setError(caught instanceof Error ? caught.message : "Could not save the review.");
    } finally {
      setSaving(false);
    }
  }

  return (
    <section className="mt-6 space-y-4 border-t border-line pt-5" aria-labelledby="review-title">
      <div>
        <h2 id="review-title" className="text-h3 font-semibold text-ink">
          How was it?
        </h2>
        <p className="mt-1 text-small text-muted">
          Only people who marked themselves going can review this meetup.
        </p>
      </div>

      {RATING_ROWS.map((row) => (
        <StarRow key={row.key} label={row.label} value={values[row.key]} onChange={setters[row.key]} />
      ))}

      <label className="field-group">
        <span className="label">Anything you want to share? (optional)</span>
        <textarea
          className="field min-h-20 resize-y"
          maxLength={1000}
          value={feedback}
          onChange={(event) => setFeedback(event.target.value)}
          placeholder="What worked, what could be better?"
        />
      </label>

      <div>
        <p className="label">Vibe tags (optional)</p>
        <div className="mt-2 flex flex-wrap gap-2">
          {VIBE_TAGS.map((tag) => {
            const active = tags.includes(tag);
            return (
              <button
                key={tag}
                type="button"
                aria-pressed={active}
                onClick={() => toggleTag(tag)}
                className={`rounded-full border px-3 py-1.5 text-[0.75rem] font-medium transition ${
                  active
                    ? "border-forest bg-forest text-white"
                    : "border-line bg-surface text-muted hover:border-ink/25 hover:text-ink"
                }`}
              >
                {tag}
              </button>
            );
          })}
        </div>
      </div>

      <div>
        <label className="label" htmlFor="review-photos">
          Photos (optional, up to 4)
        </label>
        <input
          id="review-photos"
          type="file"
          multiple
          accept="image/jpeg,image/png,image/webp,image/gif"
          className="mt-1 block w-full text-small text-muted file:mr-3 file:rounded-full file:border-0 file:bg-brand-soft file:px-3 file:py-1.5 file:text-small file:font-semibold file:text-brand"
          onChange={(event) => void addPhotos(event.target.files)}
          disabled={photos.length >= 4 || uploading !== null}
        />
        {uploading ? <p className="hint">Uploading {uploading}…</p> : null}
        {photos.length > 0 ? (
          <div className="mt-2 flex flex-wrap gap-2">
            {photos.map((photo) => (
              <div key={photo.id} className="relative h-16 w-16 overflow-hidden rounded-sm border border-line">
                {/* eslint-disable-next-line @next/next/no-img-element */}
                <img src={imageUrl(photo.url)} alt="Review attachment preview" className="h-full w-full object-cover" />
                <button
                  type="button"
                  aria-label="Remove photo"
                  className="absolute right-0.5 top-0.5 flex h-5 w-5 items-center justify-center rounded-full bg-ink/70 text-white"
                  onClick={() => setPhotos((current) => current.filter((item) => item.id !== photo.id))}
                >
                  <Icon name="x" size={11} />
                </button>
              </div>
            ))}
          </div>
        ) : null}
      </div>

      {notice ? <Alert tone="success">{notice}</Alert> : null}
      {error ? <Alert tone="danger">{error}</Alert> : null}

      <button type="button" className="btn-primary" onClick={() => void submit()} disabled={saving || uploading !== null}>
        {saving ? "Saving…" : "Submit review"}
      </button>
    </section>
  );
}
