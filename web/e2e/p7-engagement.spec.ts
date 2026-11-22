import { expect, test } from "@playwright/test";
import {
  API_BASE,
  completeProfile,
  createGroup,
  credentials,
  interestIds,
  loginViaUi,
  registerViaApi,
} from "./support/api";

test("P7: onboarding gates discovery, approval joins and notifications work", async ({ page, request }) => {
  const owner = credentials("p7own");
  const ownerAuth = await registerViaApi(request, owner);
  const catalogue = await interestIds(request, ownerAuth.token);
  const picks = Object.values(catalogue).slice(0, 2);
  await completeProfile(request, ownerAuth.token, picks);

  const applicant = credentials("p7app");
  const applicantAuth = await registerViaApi(request, applicant);

  // A brand-new account cannot reach discovery until onboarding is complete.
  const blocked = await request.get(`${API_BASE}/v1/activities?lat=52.52&lng=13.405`, {
    headers: { Authorization: `Bearer ${applicantAuth.token}` },
  });
  expect(blocked.status()).toBe(403);
  expect((await blocked.json()).error.code).toBe("ONBOARDING_REQUIRED");

  await completeProfile(request, applicantAuth.token, picks);

  const group = await createGroup(request, ownerAuth.token, {
    name: "P7 approval circle",
    joinPolicy: "APPROVAL",
  });

  const requested = await request.post(`${API_BASE}/v1/groups/${group.group_id}/join-requests`, {
    headers: { Authorization: `Bearer ${applicantAuth.token}` },
    data: { reason: "I would like to join this small circle", share_workplace: false },
  });
  expect(requested.status(), await requested.text()).toBe(200);

  // The owner sees the applicant card with the reason and can approve it.
  await loginViaUi(page, owner);
  await page.goto(`/groups/${group.group_id}`);
  await expect(page.getByRole("heading", { name: "Join requests" })).toBeVisible();
  await expect(page.getByText("I would like to join this small circle")).toBeVisible();
  await page.getByRole("button", { name: "Approve" }).first().click();
  await expect(page.getByText(/Applicant approved/)).toBeVisible();

  // The applicant is notified and becomes an active member.
  const notifications = await request.get(`${API_BASE}/v1/notifications`, {
    headers: { Authorization: `Bearer ${applicantAuth.token}` },
  });
  expect(notifications.status()).toBe(200);
  const feed = await notifications.json();
  expect(feed.items.some((item: { type: string }) => item.type === "JOIN_REQUEST_APPROVED")).toBe(true);

  const detail = await request.get(`${API_BASE}/v1/groups/${group.group_id}`, {
    headers: { Authorization: `Bearer ${applicantAuth.token}` },
  });
  expect((await detail.json()).group.my_status).toBe("ACTIVE");

  // Notification centre shows the approval and marking all read clears the badge.
  await loginViaUi(page, applicant);
  await page.goto("/notifications");
  await expect(page.getByText(/Join request approved/i).first()).toBeVisible();
  await page.getByRole("button", { name: "Mark all read" }).click();
  await expect(page.getByText("You are all caught up.")).toBeVisible();

});
