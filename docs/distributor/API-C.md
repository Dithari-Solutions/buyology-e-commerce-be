# Checkpoint 2, part C: backend leftovers (supplier 2FA reset, push tokens, Dithari texts)

Status: **implemented**, checked against the merged code on 29 Nov 2026. Implemented in this repository (the admin
user and supplier endpoints, push tokens, texts, emails and the photo stamp; outside the distributor package),
migrations V96–V97. It sits beside the distributor contracts [API.md](API.md), [API-A.md](API-A.md) and
[API-B.md](API-B.md). Every response keeps the `ApiResponse` envelope `{ statusCode, message, data }`.
Nothing here removes or renames a field; every change is additive or a text change.

## 1. Supplier 2FA reset (Dithari admin dashboard)

A supplier is a privileged account with Google Authenticator 2FA. A SUPERADMIN resets it with the
existing users endpoint, which needs the supplier's `users.id`.

| Method | Path | Who | `data` |
|---|---|---|---|
| GET | `/api/admin/suppliers/{supplierId}/detail` | `supplier:application:read` | `SupplierDetail` (unchanged) |
| GET | `/api/admin/suppliers/{applicationId}` | `supplier:application:read` | `SupplierApplication` + **`userId`** (new) |
| GET | `/api/admin/suppliers?status=&page=&size=` | `supplier:application:read` | page of `SupplierApplication` + **`userId`** (new) |
| POST | `/api/admin/users/{userId}/mfa/reset` | **SUPERADMIN only** (403 for everyone else) | `null` |

```
SupplierDetail      = { id, applicationId, userId: string (users.id), businessName, contactEmail, contactPhone?,
                        status: "ACTIVE"|"SUSPENDED"|"TRASHED", frozenAt?, frozenBy?, deletedAt?, deletedBy?,
                        createdAt, updatedAt }              // userId was already sent; this is the field to use
SupplierApplication = { ...existing fields, supplierId: string|null, passwordSet: boolean|null,
                        userId: string|null }               // NEW: users.id of the approved supplier, null until approved
```

Reset call: `POST /api/admin/users/{userId}/mfa/reset`, no body, staff bearer token. Answers 200 with
`message` either "Two-factor authentication has been reset and the user's sessions ended. They set up
their authenticator again on their next sign-in." (it had 2FA) or "This user did not have two-factor
authentication configured." (nothing to reset). The reset also signs the supplier out everywhere. Show the
button only when `isSuperAdmin()` and `userId` is present (an application that is not approved has no
account). Same confirmation wording as the admin page (`AdminDetail.tsx`): check who is asking first,
because whoever has the password can then enrol their own phone.

## 2. Push notifications (mobile app; no app change needed)

| Method | Path | Auth | Body | `data` |
|---|---|---|---|---|
| POST | `/api/v1/notifications/register-token` | bearer (any signed-in user) | `{ fcmToken: string (1–512), deviceType: "IOS"\|"ANDROID" }` | `null` |
| DELETE | `/api/v1/notifications/register-token?deviceType=IOS` | bearer | | `null` (unchanged) |
| POST | `/auth/refresh/logout` | refresh cookie (no bearer needed) | none | `null` (unchanged shape) |

- **Register** now hands the device over: the same token is first removed from every other account, so one
  phone only ever receives the pushes of the account signed in on it. The registration is tied to the
  sign-in session that made it. A token longer than 512 characters is a `400`.
- **Logout** (`/auth/refresh/logout`, which the app already calls with the refresh cookie and no bearer) now
  also removes the push token registered under that session, so it works when the access token has
  already expired. A phone that registered before this release (no session recorded) has its account's
  unbound tokens removed on a mobile sign-out instead.
- Access tokens gain a `sid` claim (the session id). Clients must treat it as opaque and need not read it.

## 3. Text and data changes clients may notice

- `GET /api/warranty/{serial}`: `soldBy` is now stored on each card when it is issued: **"Dithari"** for cards
  issued from this release on; cards issued before keep **"Buyology"**.
- `GET /api/privacy/cookies`: `cookies[].provider` reads "Dithari" / "Dithari API" (was "Buyology" /
  "Buyology API"). Cookie names, categories and `version` ("2026-10-16") are unchanged, so stored consents
  stay valid.
- `GET /api/admin/revenue/platform`: `scopeLabel` is "Dithari" (was "Buyology"). Revenue PDF titles, the store
  product catalogue PDF footer and the PDF logo are Dithari.
- Storefront assistant: introduces itself as Dithari's assistant.
- Emails: footers print `LEGAL_NAME` and `LEGAL_ADDRESS` (below). Order confirmation and order status emails
  link to `WEB_BASE_URL` like every other email (they were fixed to https://buyology.online).
- Partnership invitation (`GET /api/admin/partnership/invitations/template` preview, as before): `version` is now
  `"2026-11-29"` and the footer prints the legal name. Both dashboards take the version from the preview, so
  nothing changes for them; a page holding a preview from before the deploy gets the existing 409 "The email
  template changed. Refresh the preview before submitting."
- Product photos uploaded from this release on are stamped with the Dithari logo instead of the Buyology one:
  same place (centred), same size (20% of the photo width, the stamp is 209x44 like the old one), same 55%
  opacity, same rule (products/ images only). Photos uploaded before keep the Buyology stamp: it is part of
  the stored image file, so only re-uploading a clean original removes it.
- Quiqup jobs say "Dithari order BUY-…" in their notes; ERPNext Sales Invoices say "Dithari order …" in
  `remarks`. The order reference format (`BUY-XXXXXXXX`) is unchanged.

## 4. Settings (all optional)

| Env var | Property | Default | Effect |
|---|---|---|---|
| `LEGAL_NAME` | `app.legal-name` | `Dithari` | Company name in every email footer that names the company, and in the B2B quote email's "Seller" block (the OTP and registration emails have no company footer) |
| `LEGAL_ADDRESS` | `app.legal-address` | blank | Registered address after the name (footers and the B2B "Seller" block); blank prints "United Arab Emirates" as today |
| `WATERMARK_ENABLED` | `watermark.enabled` | `true` | Existing setting that never reached the container; `false` stops stamping newly uploaded product photos |
| `WATERMARK_LOGO` | `watermark.logo` | `classpath:report/watermark-logo.png` (the Dithari stamp) | Another stamp image, `classpath:` or `file:` only (a file must exist inside the container); blank, another scheme or an unreadable image = the shipped Dithari stamp |

Wired through `application-prod.properties`, `docker-compose.app.yml` (production values come from the
servers' settings file, template `deploy/backend.env.example`, see `docs/ops/server-env.md`),
`docker-compose.dev.yml` and `.env.dev.example`. Footer shapes: "Name · Address" (support, repair, sell,
order emails and account emails), "© Name. All rights reserved." followed by the address on its own line
(refund, supplier, B2B membership, promo, payment-message emails), and an added "Name · Address" line under
the reason in the newsletter, newsletter confirmation, streak reminder and abandoned-cart emails.

## Changelog
- Checked against the merged code on 29 Nov 2026 (documentation only): the status line and headings are
  written for readers of this repository; the B2B quote email's "Seller" block prints `LEGAL_NAME` and
  `LEGAL_ADDRESS` like the footers (the settings table said it still printed Dithari).
- Draft 3: the product-photo stamp is the Dithari logo; new setting `WATERMARK_LOGO`.
- Draft 2 (implemented): as draft 1, plus the `WATERMARK_ENABLED` wiring, the partnership template version,
  and the Quiqup/ERPNext note wording.
- Draft 1: first version, written before the code.
