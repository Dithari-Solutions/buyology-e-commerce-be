# Distributor backend API, checkpoint 2, part B: programme and network

Status: **implemented and merged**, checked against the merged code on 29 Nov 2026. Implemented in this
repository: packages `com.buyology.ecommerce.distributor.{programme,reseller,lead,sellout,target,mdf,agreement,compliance,support}`,
migrations V90–V95. It follows the distributor dashboard's mock modules (`src/lib/resellers`, `leads`, `sell-out`,
`targets`, `mdf`, `agreement`, `documents`, `support`, `programme`). Paths, field names, enum values and error
codes below are what the code does; changes are in the Changelog at the end. Payouts and in-app notifications go
through part A's credit notes and feed ([API-A.md](API-A.md), section 10 below).

Everything in checkpoint 1's [API.md](API.md) section 0 still applies: the `ApiResponse` envelope
`{ statusCode, message, data }`, errors with `data.code` (plus details), the empty 403 for unauthenticated calls,
`X-Client-Type: distributor`, money as JSON numbers with 2 decimals in `currency` (USD), ISO-8601 UTC times,
`YYYY-MM-DD` dates, unknown request fields refused with 400 "Malformed or unreadable request body" (no code)
unless a body says it ignores them, UUID path ids answered 400 (no code) when malformed, company scope (another
company's id is `404 not_found`), and the 300/min per-member budget on `/api/distributor/**`.

## 0. Conventions for this part

- **Calendar.** Days, months (`YYYY-MM`), quarters (`YYYY-Qn`) and years are Dubai days (UTC+4), as in the
  dashboard's `programme/dates.ts` and `sell-out/periods.ts`. An "end of day" deadline is 23:59:59.999 Dubai.
- **Who did it (`by`).** A team member's name, or Dithari: spelled `"Dithari"` in lead and sell-out events and
  `"dithari"` in MDF, document and support events, exactly as the mock does (the pages already translate both).
- **Ids.** Resellers, files, contacts, addresses, notes and events: UUID strings. Leads: `LD-NNNNN` (own counter
  from 10001) plus `uuid`. MDF requests: `MDF-YYMMDD-NNNN`, tickets: `SUP-YYMMDD-NNNN`, credit notes:
  `CN-YYMMDD-NNNN` (the shared document counter of checkpoint 1), each with `uuid`. Paths accept the number or
  the UUID. Sell-out reports are addressed by period, targets by quarter, documents by kind, the agreement by the
  company, amendments by `AMD-NN`. Reseller ids, file ids and the admin `{companyId}` path segments are UUID-only
  (a malformed one is a 400 with no code).
- **Numbers.** Money has 2 decimals. Rates and settings in percent (`discountPercent`, `accrualPercent` and
  `mdfAccrualPercent`, the rebate tiers' `fromPercent`/`ratePercent`, a closed quarter's or a payout's
  `ratePercent`) are plain numbers without trailing zeros: `5`, not `5.00`.
- **Files (MDF proofs, compliance documents, support attachments).** Upload first with
  `POST /api/distributor/programme/files`, then send `{ id }` references in the record's body (each file is used
  once). PDF, PNG or JPEG judged by their bytes, at most 10 MB, stored privately under
  `distributor-programme/<companyId>/<purpose>/`, handed out only as 10-minute presigned links through the
  record's own `.../url` endpoint. A file never attached is deleted after 24 hours. Sell-out CSVs have their own
  import endpoint (section 3).
- **`StoredFile`** = `{ id: uuid, name, type: "application/pdf"|"image/png"|"image/jpeg"|"text/csv", size, uploadedAt }`
  (checkpoint 1's shape).
- **Request bodies** follow checkpoint 1's rule (a field the body does not list is refused with 400), except file
  references (`proofs`, `attachments`, `file`): those are `{ id }` objects that ignore extra fields, so a whole
  `StoredFile` can be sent back as it came. Sell-out `lines` items also ignore extra fields (a client `key`).
- **Emails** go through EmailService in the Dithari layout after the change commits (plain text, every value
  escaped), with a button to the page concerned. Each section lists who receives what. Emails to the
  distributor's team follow each member's email preference for the event (`PUT /api/distributor/notification-preferences`,
  API-A section 9); the in-app entry always arrives. Emails to Dithari staff and the reseller invite are not
  preference-controlled.
- **In-app notifications.** Every event the mock passes to `emitNotification` is also published inside the
  backend with the same `event` name, `params` and `href`, and lands in the team's in-app feed (section 10). API-A
  section 9 lists the events, their params, links and recipients.
- **Role matrix** = the dashboard's `permissions.ts`, enforced on every endpoint (`DistributorAction`).
- **Admin endpoints**: staff session and `SUPERADMIN`, or the permission named. New permissions, seeded and given
  to SUPERADMIN at start-up like checkpoint 1's: `distributor:programme` (leads, sell-out review, targets, MDF,
  agreements, compliance documents) and `distributor:support` (the support inbox). Reads also accept
  `distributor:view`. Settling money (a rebate, an approved MDF claim) needs `distributor:payments`; rejecting an
  MDF claim is a programme decision (`distributor:programme`). Admin answers name the distributor
  `company: { id, name, countryCode }`, except leads and resellers, whose own `company` is a business name: there
  it is `distributor`.

### New error codes
`invite_cooldown` 429, `invite_limit` 429, `upload_limit` 429, `reseller_in_use` 409, `territory_invalid` 400,
`price_levels_invalid` 400, `lead_converted` 409, `company_not_found` 400, `csv_invalid` 400 (with `problem`),
`period_invalid` 404, `quarter_invalid` 400, `quarter_open` 409, `rebate_settled` 409, `target_invalid` 400,
`agreement_not_found` 404, `agreement_number_taken` 409, `amendment_not_found` 404, `proof_required` 400,
`proof_too_many` 400, `file_invalid` 400 (unknown, another company's, wrong purpose or already used),
`assignee_invalid` 400, `document_kind_invalid` 404. Everything else reuses existing keys: `forbidden`,
`not_found`, `invalid_input` (+`field`), `reason_required`, `note_required`, `comment_required`,
`message_required`, `member_not_found`, `reseller_exists`, `not_invited`, `not_active`, `not_suspended`,
`lead_answered`, `lead_step`, `sell_out_locked`, `sell_out_empty`, `sell_out_invalid`, `final_status`,
`rebate_nothing_to_settle`, `mdf_not_editable`, `mdf_date_past`, `mdf_date_after_expiry`, `mdf_over_available`,
`mdf_claim_too_early`, `mdf_over_approved`, `document_expiry_past`, `document_type`, `document_size`,
`link_not_found`, `ticket_closed`, `ticket_resolved`, `ticket_reopen_window`, `rate_limited`.

## 1. Resellers (the distributor's own network)

Resellers do not sign in in this checkpoint: an invite is a record plus an email to the reseller's contact.
The distributor marks the reseller active once it has joined (`/activate`, replacing the mock's /demo accept).

| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| GET | `/api/distributor/resellers` | `resellers.view` (owner, buyer) | | `ResellerRow[]` (by company name) | |
| GET | `/api/distributor/resellers/{id}` | `resellers.view` | | `ResellerDetail` | |
| GET | `/api/distributor/resellers/config` | `resellers.view` | | `ResellerConfig` | |
| PUT | `/api/distributor/resellers/config/price-levels` | `resellers.manage` (owner) | `{ priceLevels: PriceLevel[] }` | `ResellerConfig` | `price_levels_invalid` |
| GET | `/api/distributor/resellers/account-managers` | `resellers.view` | | `[{ id: memberId, name }]` (active members) | |
| POST | `/api/distributor/resellers` | `resellers.manage` | `InviteResellerInput` | `Reseller` (201); emails the contact | `invalid_input`, `territory_invalid`, `member_not_found` 404, `reseller_exists` 409, `invite_limit` 429 |
| PATCH | `/api/distributor/resellers/{id}` | `resellers.manage` | `ResellerUpdate` | `Reseller` | same as above |
| POST | `/api/distributor/resellers/{id}/resend-invite` | `resellers.manage` | | `Reseller` | `not_invited` 409, `invite_cooldown` 429 (10 min), `invite_limit` 429 (5 sends) |
| POST | `/api/distributor/resellers/{id}/activate` | `resellers.manage` | | `Reseller` (status active, `joinedAt`, event `joined`) | `not_invited` 409 |
| POST | `/api/distributor/resellers/{id}/price-level` | `resellers.manage` | `{ level: PriceLevelId, reason?: string (≤500) }` | `Reseller` (unchanged when same level) | `invalid_input` |
| POST | `/api/distributor/resellers/{id}/suspend` | `resellers.manage` | `{ reason: string (5–500) }` | `Reseller` | `reason_required` 400, `not_active` 409 |
| POST | `/api/distributor/resellers/{id}/reactivate` | `resellers.manage` | `{ reason: string (5–500) }` | `Reseller` | `reason_required`, `not_suspended` 409 |
| POST | `/api/distributor/resellers/{id}/notes` | `resellers.view` | `{ text: string (1–2000) }` | `Reseller` | `note_required` 400 |
| DELETE | `/api/distributor/resellers/{id}` | `resellers.manage` | | `null` | `reseller_in_use` 409 (a submitted sell-out line names it; suspend instead) |
| GET | `/api/distributor/resellers/export` | `resellers.view` | | `text/csv` attachment (UTF-8 with BOM, the list's columns, cells starting with `= + - @` prefixed with `'`) | |
| GET | `/api/distributor/network/summary` | any role | | `NetworkSummary` | |

```
PriceLevelId = "level_1" | "level_2" | "level_3"
PriceLevel = { id: PriceLevelId, discountPercent: number (0–90, 2 dp) }   // off the distributor's list price
ResellerConfig = { priceLevels: PriceLevel[3], territory: string[] (ISO alpha-2), currency: "USD" }
  // levels: the company's own (default 5 / 10 / 15). territory: the agreement's (section 6), else the company's country.
ResellerStatus = "invited" | "active" | "suspended"
ResellerContact = { id: uuid, name, title, email, phone, primary: boolean }
ResellerAddress = { id: uuid, kind: "billing"|"delivery", line1, line2, city, country (alpha-2) }
ResellerNote = { id: uuid, at, authorName, text }
ResellerEvent = { id: uuid, at, kind: "invited"|"invite_resent"|"joined"|"level_changed"|"suspended"|"reactivated"|"converted_from_lead",
                  by: string ("" for the reseller itself), reason?, from?: PriceLevelId, to?: PriceLevelId, leadId?: "LD-…" }
Reseller = { id: uuid, company, city, country (alpha-2), status, priceLevel, accountManagerId: memberId,
             contacts: ResellerContact[], addresses: ResellerAddress[], notes: ResellerNote[] (newest first),
             history: ResellerEvent[] (newest first), createdAt,
             invite?: { email, sentAt, lastSentAt, sendCount }, joinedAt?, suspension?: { at, by, reason },
             lastOrderAt?, lastPurchasePeriod?: "YYYY-MM", leadId?: "LD-…" }
ResellerRow = Reseller + { accountManagerName: string|null, primaryContact: ResellerContact|null,
                           stats: { year, units, value } }      // this calendar year, from sell-out reports
ResellerDetail = ResellerRow + { months: [{ period: "YYYY-MM", units, value }], topProducts: [{ sku, name, units, value }] (≤5) }
AdminResellerRow = ResellerRow + { distributor: { id, name, countryCode } }
InviteResellerInput = { company (2–120), contactName (2–80), email (≤160), phone (^\+?[0-9][0-9 ()-]{6,19}$),
                        city (1–60), country (alpha-2, inside the territory), priceLevel, accountManagerId }
ResellerUpdate = { company?, city?, country?, accountManagerId?,
                   contacts?: [{ id?: uuid, name (2–80), title? (≤60), email (≤160), phone, primary: boolean }] (1–10, exactly one primary),
                   addresses?: [{ id?: uuid, kind, line1 (1–120), line2? (≤120), city (1–60), country (alpha-2) }] (0–10) }
  // A list sent replaces the whole list; an item with a known id keeps its id. Fields left out are unchanged.
```
Rules and differences from the TS types: in `GET /resellers` the rows carry `notes: []` and `history: []` (the
detail and every write answer carry them in full, newest first). `city` is free text (any city, not the mock's list). Values (`stats.value`,
`months[].value`, `topProducts[].value`) are units sold to the reseller × the distributor's list price (its
catalog unit price) × (1 − the reseller's current level discount), from submitted sell-out lines that name the
reseller. `lastOrderAt` is the start (Dubai) of the latest reported month in which the reseller bought, and
`lastPurchasePeriod` that month. `months` is a continuous run of reported months (missing months as 0), at most
12, ending with the latest report. Duplicate check (`reseller_exists`): same company name or same contact email in
the company's network (case-insensitive). The account manager must be an active member of the team
(`member_not_found` 404 otherwise). Invites are capped at 50 in any 24 hours per company, resellers created by
converting a lead included (`invite_limit` 429).
Emails: invite (to the reseller contact: who invited them, the distributor's contact details; no link, no
sign-in). `reseller_joined` notification on activate.

### Admin `/api/admin/distributor-resellers` (read only: `distributor:view` or `distributor:programme`)
| Method | Path | Body | Answer |
|---|---|---|---|
| GET | `/?companyId=` (required) | | `AdminResellerRow[]` (by company name; rows carry `notes: []` and `history: []` as above) |

The distributor manages its network; Dithari staff only read it. Errors: `company_not_found` 400 (an unknown
company). `companyId` is a required UUID query parameter: a missing or malformed one is a plain 400 with no
`data.code` ("Required parameter 'companyId' is missing", "Invalid value … for parameter 'companyId'").

```
NetworkSummary = {
  resellers: { active, suspended, invitesPending } | null,                  // null without resellers.view
  leads: { awaitingResponse, overdue, dueSoon, open } | null,              // null without leads.manage
  sellOut: { current: { period, status, dueDate, overdue, href: "/sell-out/YYYY-MM" }, needsAction,
             lastMonth: { period, status, unitsSold, unitsOnHand, sellThrough: number|null, weeksOfStock: number|null } | null } | null
}                                                                             // sellOut null without sellOut.submit
```

## 2. Leads

Dithari staff create a lead and assign it to a distributor; the distributor accepts or declines within
`DISTRIBUTOR_LEAD_RESPONSE_HOURS` (48); accepted leads go contacted → qualified → converted (creates a reseller
invite) or lost.

### Distributor (`leads.manage`: owner, buyer)
| Method | Path | Body | `data` | Errors |
|---|---|---|---|---|
| GET | `/api/distributor/leads` | | `LeadView[]` (newest assignment first) | |
| GET | `/api/distributor/leads/{id}` | | `LeadView` | |
| POST | `/api/distributor/leads/{id}/accept` | | `LeadView` | `lead_answered` 409 |
| POST | `/api/distributor/leads/{id}/decline` | `{ reason: LeadDeclineReason, detail?: string (≤500; ≥3 when reason is other) }` | `LeadView` | `reason_required` 400, `lead_answered` 409 |
| POST | `/api/distributor/leads/{id}/advance` | `{ step: "contacted"\|"qualified" }` | `LeadView` | `lead_step` 409 |
| POST | `/api/distributor/leads/{id}/lost` | `{ reason: LeadLostReason, detail? }` | `LeadView` | `reason_required`, `lead_step` 409 |
| POST | `/api/distributor/leads/{id}/convert` | `{ createReseller: boolean, priceLevel: PriceLevelId, accountManagerId }` | `LeadView` (with `resellerId`, `reseller`) | `lead_step` 409 (not qualified), reseller invite errors |
| POST | `/api/distributor/leads/{id}/notes` | `{ text (1–2000) }` | `LeadView` | `note_required` |

```
LeadKind = "reseller_application" | "customer_enquiry";  LeadSource = "website"|"dithari_sales"|"trade_show"|"referral"
LeadStatus = "new"|"accepted"|"declined"|"contacted"|"qualified"|"converted"|"lost"
LeadDeclineReason = "outside_territory"|"no_capacity"|"not_a_fit"|"duplicate"|"other"
LeadLostReason = "no_response"|"price"|"went_elsewhere"|"not_qualified"|"other"
Lead = { id: "LD-…", uuid, kind, source, company, contactName, email, phone, city, country (alpha-2),
         interest: { categories: string[] (ERP item groups), units: int, frequency: "monthly"|"one_off" }, message,
         assignedAt, respondBy, status, respondedAt?, declineReason?, lostReason?, reasonDetail?, resellerId?,
         notes: [{ id, at, authorName, text }] (newest first), history: LeadEvent[] (oldest first) }
LeadEvent = { id, kind: "assigned"|"accepted"|"declined"|"contacted"|"qualified"|"converted"|"lost", at,
              by ("Dithari" for assignments), reason?, detail?, late?: true }
LeadView = Lead + { overdue: boolean, dueSoon: boolean (new, < 6 h left), reseller?: { id, company, status } }
```
A distributor sees only its current assignment: after Dithari reassigns a lead, the previous distributor no
longer sees it, and the new one sees the history and notes from its own assignment on. Converting a
`reseller_application` always creates the reseller; a `customer_enquiry` only with `createReseller: true`.
Jobs (hourly, once across both servers): `lead_due_soon` (≤ 12 h left, once per assignment) and `lead_overdue`
(past `respondBy`, once per assignment; also tells Dithari staff). Emails: new lead (owners + buyers, and the
`lead_assigned` notification), due soon, overdue.

### Admin `/api/admin/distributor-leads` (read: `distributor:view` or `distributor:programme`; write: `distributor:programme`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?companyId=&status=&q=` | | `AdminLead[]` (newest first; `q` matches number, company, contact, email) |
| GET | `/{id}` | | `AdminLead` |
| POST | `/` | `LeadInput` | `AdminLead` (201); assigns to `companyId` with 48 h to respond |
| PATCH | `/{id}` | any `LeadInput` field (a `companyId` in the body is accepted and ignored: reassign to move the lead) | `AdminLead` (not when converted: `lead_converted` 409) |
| POST | `/{id}/reassign` | `{ companyId: uuid, note?: string (≤500) }` | `AdminLead` (status back to new, new deadline) |

```
LeadInput = { companyId: uuid, kind, source, company (2–120), contactName (2–80), email (≤160), phone, city (1–60),
              country (alpha-2), interest: { categories: string[] (≤10, each ≤80), units: int (1–1,000,000), frequency },
              message (1–2000) }
AdminLead = LeadView + { distributor: { id, name, countryCode }, assignments: [{ companyId, companyName, assignedAt, respondBy, status }] }
```
`company` stays LeadView's own field (the lead's business name); the assigned distributor is `distributor`.
`assignments` are oldest first. The last one is the current assignment, with the lead's `respondBy` and `status`.
An earlier one has the deadline it had (assigned + the response hours) and status `declined` (that distributor
declined it) or `reassigned`.
Errors: `company_not_found` 400 (unknown or suspended distributor), `lead_converted` 409, `invalid_input` 400.
Reassigning to the same company is refused as `invalid_input` (`field: companyId`).

## 3. Sell-out reports

One report per month, due by the end of the `DISTRIBUTOR_SELL_OUT_DUE_DAY` (5th) of the next month. The
"current" period is last month until the 5th, this month from the 6th (mock rule). Periods run from the month
the company joined (not before `DISTRIBUTOR_SELL_OUT_FIRST_PERIOD` when set) to the current one, at most 24.

### Distributor (`sellOut.submit`: owner, buyer, logistics)
| Method | Path | Body | `data` | Errors |
|---|---|---|---|---|
| GET | `/api/distributor/sell-out/overview` | | `SellOutOverview` | |
| GET | `/api/distributor/sell-out/reports` | | `SellOutReport[]` (newest first) | |
| GET | `/api/distributor/sell-out/reports/{period}` | | `SellOutReport` | `period_invalid` 404 |
| GET | `/api/distributor/sell-out/editor-data` | | `{ skus: SkuFacts[], resellers: [{ id, company, status, priceLevel }] }` | |
| PUT | `/api/distributor/sell-out/reports/{period}/draft` | `SellOutReportInput` | `SellOutReport` | `sell_out_locked` 409, `period_invalid`, `invalid_input`, `file_invalid` 400 (`uploadId` is not one of the company's imports, or belongs to another report) |
| POST | `/api/distributor/sell-out/reports/{period}/submit` | `SellOutReportInput` | `SellOutReport` | `sell_out_empty` 400, `sell_out_invalid` 400 (with `problems: LineProblem[]`), `sell_out_locked` 409, `file_invalid` 400 |
| POST | `/api/distributor/sell-out/import` | multipart: part `file` (CSV ≤ 5 MB), field `period` | `CsvImport` | `csv_invalid` 400, `period_invalid` 404 (a month outside the company's periods), `sell_out_locked`, `document_size`, `document_type`, `upload_limit` 429 |
| GET | `/api/distributor/sell-out/reports/{period}/upload/url` | | `{ url, expiresAt }` (10 min) | `not_found` |

```
SellOutStatus = "not_started"|"draft"|"submitted"|"accepted"|"needs_correction"
SellOutLine = { sku, unitsSold: int, unitsOnHand: int, resellerId?: uuid }
DraftLine = { sku: string, unitsSold: string, unitsOnHand: string, resellerId: string ("" = other customers), resellerInput?: string }
SellOutReportInput = { lines: DraftLine[] (≤1000), uploadId?: uuid|null }
  // uploadId: the CSV from /import. Left out or null clears the report's CSV, so send it on every draft and submit.
SellOutEvent = { kind: "submitted"|"resubmitted"|"accepted"|"correction_requested", at, by, comment? }
SellOutTotals = { lines, unitsSold, unitsOnHand, value, sellThrough: number|null (0–1), weeksOfStock: number|null }
SellOutReport = { period, status, lines: SellOutLine[], draft?: DraftLine[], createdAt?, updatedAt?, updatedBy?,
  firstSubmittedAt?, submittedAt?, submittedBy?, decidedAt?, correctionComment?, upload?: StoredFile,
  history: SellOutEvent[], dueDate: "YYYY-MM-DD", dueAt, correctionDueAt?, overdue, late, periodEnded, editable,
  isCurrent, totals: SellOutTotals }      // totals: of the submitted lines, or of the valid draft lines while open
LineProblem = { index: int, field: "sku"|"unitsSold"|"unitsOnHand"|"reseller",
  code: "required"|"unknown_sku"|"not_number"|"negative"|"not_whole"|"too_large"|"duplicate"|"on_hand_repeated"|"unknown_reseller", value? }
SkuFacts = { sku, name, category: string|null (ERP item group), listPrice: number }
CsvImport = { lines: DraftLine[], rowNumbers: int[] (file rows, header = 1), problems: LineProblem[], upload: StoredFile }
  // csv_invalid details: { problem: "empty"|"header"|"unclosed_quote"|"no_rows"|"too_many_rows"|"encoding", row?, missing?: string[] }
SellOutOverview = { current: SellOutReport, reports: SellOutReport[], needsAction: SellOutReport[], latestReported: SellOutReport|null,
  months: [{ period, unitsSold, unitsOnHand, value, sellThrough }] (≤12, oldest first),
  categories: [{ category: string, units, value }] (last 6 reported months), topSkus: [{ sku, name, category, units, value, onHand }] (≤8) }
```
Rules = the mock's `validation.ts` and `csv.ts`, run on the server: a known SKU (any ERPNext item in the distributor
catalog mirror, matched ignoring case; stored in its catalog spelling), whole counts 0–1,000,000, one line per
SKU per reseller, stock on hand on one line per SKU, reseller ids of this company. CSV: RFC 4180 quotes, UTF-8
BOM, CRLF/LF/CR, `,` `;` or tab, header names and aliases as the mock (`sku`, `units_sold`, `units_on_hand`,
`reseller` = id or company name, case-insensitive), at most 1000 rows. An empty file, or one that is not text
(NUL bytes; PDF, ZIP, XLS, PNG, JPEG or GIF signatures; a UTF-16 byte order mark), is `document_type`; text that
is not valid UTF-8 is `csv_invalid` with `problem: "encoding"` (save it as "CSV UTF-8"). The import stores the CSV
and returns the lines for the editor; nothing is saved until draft or submit. Values are at each reseller's level
(list price for other customers). Locked: submitted and accepted reports; needs_correction reopens it. Correction
deadline: 5 days after Dithari's request, never before the due date.
Jobs (daily, 09:00 Dubai): `sell_out_due` (current period not submitted, ≤ 7 days to the deadline, once per period)
and `sell_out_overdue` (once per period and state). Emails: due, overdue, accepted, correction requested (owners +
buyers + logistics); submitted (Dithari staff).

### Admin `/api/admin/distributor-sell-out` (read: view or programme; write: `distributor:programme`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/reports?companyId=&status=&period=` | | `AdminSellOutReport[]` (stored reports only, newest first) |
| GET | `/reports/{companyId}/{period}` | | `AdminSellOutReport` |
| POST | `/reports/{companyId}/{period}/accept` | | `AdminSellOutReport` (`final_status` 409 unless submitted) |
| POST | `/reports/{companyId}/{period}/request-correction` | `{ comment (5–1000) }` | `AdminSellOutReport` (`comment_required` 400) |
| GET | `/reports/{companyId}/{period}/upload/url` | | `{ url, expiresAt }` |

`AdminSellOutReport` = `SellOutReport` + `{ company: { id, name, countryCode }, resellers: { [resellerId]: companyName } }`.

## 4. Targets and rebates

Quarterly purchase targets per distributor, overall and per ERPNext item group. Purchases = the subtotal (before
VAT and delivery) of the company's orders that are placed, processing, shipped or delivered, by order date
(Dubai); per item group from the order units (packages split over their items). Rebate scale from
`DISTRIBUTOR_REBATE_TIERS` (default `90:1,100:2,120:3`: 90–99% earns 1%, 100–119% 2%, 120%+ 3% of the quarter's
purchases); reaching a tier is compared exactly, not on the rounded percent.

### Distributor
| Method | Path | Action | `data` |
|---|---|---|---|
| GET | `/api/distributor/targets` | `targets.view` (owner, buyer, finance) | `TargetsOverview` |

```
Quarter = { id: "2026-Q4", year, number: 1–4, start: "YYYY-MM-DD", end, days }
RebateTier = { fromPercent: number, ratePercent: number }
CategoryProgress = { category: string (item group), target, purchases, achievementPercent }
CurrentQuarterView = { quarter, target, purchases, orderCount, achievementPercent (1 dp), tier: RebateTier|null, earnedSoFar,
  nextTier: RebateTier|null, neededForNextTier, daysElapsed, daysLeft, projectedPurchases, projectedPercent,
  projectedTier: RebateTier|null, projectedRebate, categories: CategoryProgress[] }
RebatePayout = { quarter, purchases, achievementPercent, ratePercent, amount, creditNoteId: "CN-…", paidAt }
PastQuarterView = { quarter, target, purchases, achievementPercent, ratePercent, rebate, status: "no_rebate"|"pending"|"paid",
  payout?: RebatePayout, payoutOnAccount: boolean }
TargetsOverview = { current: CurrentQuarterView|null, currentQuarter: Quarter, past: PastQuarterView[] (newest first), tiers: RebateTier[] }
```
`past` = closed quarters that have a target. A settled quarter shows the payout's figures (a snapshot);
`payoutOnAccount` is true when the credit note exists on the account.

### Admin `/api/admin/distributor-targets` (read: view or programme; write: `distributor:programme`; settle: `distributor:payments`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?companyId=` (required) | | `AdminTargets` |
| PUT | `/{companyId}/{quarter}` | `TargetInput` | `QuarterTarget` |
| DELETE | `/{companyId}/{quarter}` | | `null` |
| POST | `/{companyId}/{quarter}/settle` | | `RebatePayout` (201): issues the credit note |
| GET | `/rebates?status=pending\|paid\|no_rebate&companyId=` | | `AdminRebate[]` (closed quarters with a target, newest first, max 500) |

```
TargetInput = { total: number (> 0, ≤ 1,000,000,000, 2 dp), categories?: { [itemGroup]: number ≥ 0 } (≤ 50 groups, sum ≤ total),
                closingPurchases?: { total: number ≥ 0, categories?: { [itemGroup]: number } } | null }
QuarterTarget = { quarter, total, categories: { [itemGroup]: number }, closingPurchases?: { total, categories }, updatedAt, updatedBy }
AdminTargets = { company: { id, name, countryCode }, targets: QuarterTarget[] (newest first), overview: TargetsOverview,
                 itemGroups: string[] (the catalog mirror's, for the form) }
AdminRebate = PastQuarterView + { company: { id, name, countryCode } }
```
`closingPurchases` (Dithari's closing statement) replaces the order count for a quarter older than the order
history. Errors: `quarter_invalid` 400, `target_invalid` 400 (`field`), `rebate_settled` 409 (edit, delete or settle
again after settlement), `quarter_open` 409 (settling a quarter that has not ended), `rebate_nothing_to_settle` 409
(below the first tier), `company_not_found` 400. Settling sends `rebate_settled` (owners + finance, email and
notification).

## 5. Marketing development funds (MDF)

The fund accrues `DISTRIBUTOR_MDF_ACCRUAL_PERCENT` (1) % of the calendar year's purchases (section 4's rule) and
expires at the end of the year (Dubai). draft → submitted → pre_approved | declined; after the planned date:
pre_approved → claim_submitted → claim_approved (paid as a credit note) | claim_rejected.

### Distributor (`mdf.manage`: owner, buyer)
| Method | Path | Body | `data` | Errors |
|---|---|---|---|---|
| GET | `/api/distributor/mdf` | | `MdfOverview` | |
| GET | `/api/distributor/mdf/requests/{id}` | | `MdfRequestDetail` | |
| POST | `/api/distributor/mdf/requests` | `MdfRequestInput & { submit: boolean }` | `MdfRequest` (201) | below |
| PUT | `/api/distributor/mdf/requests/{id}` | `MdfRequestInput & { submit: boolean }` | `MdfRequest` | `mdf_not_editable` 409 (not a draft), and below |
| DELETE | `/api/distributor/mdf/requests/{id}` | | `null` | `mdf_not_editable` 409 |
| POST | `/api/distributor/mdf/requests/{id}/claim` | `MdfClaimInput` | `MdfRequest` | `final_status` 409, `mdf_claim_too_early` 409, `mdf_over_approved` 409 (`approved`), `proof_required`, `proof_too_many`, `file_invalid` |
| GET | `/api/distributor/mdf/requests/{id}/proofs/{fileId}/url` | | `{ url, expiresAt }` | |

```
MdfActivityType = "event"|"digital_ads"|"pos_material"|"training"|"other"
MdfStatus = "draft"|"submitted"|"pre_approved"|"declined"|"claim_submitted"|"claim_approved"|"claim_rejected"
MdfRequestInput = { activityType, title (3–100), plannedDate: "YYYY-MM-DD", amount: number (> 0, ≤ 10,000,000, 2 dp), description (10–2000) }
MdfClaimInput = { actualAmount: number (> 0, 2 dp, ≤ the approved amount), proofs: [{ id: uuid }] (1–5, purpose mdf_proof), results (10–2000) }
MdfEvent = { status: MdfStatus, at, by ("dithari" for Dithari), note? }
MdfClaim = { submittedAt, submittedBy, actualAmount, proofs: StoredFile[], results, decidedAt?, rejectionReason?, creditNoteId? }
MdfRequest = { id: "MDF-…", uuid, fundYear, createdAt, createdBy, updatedAt, activityType, title, plannedDate, amount, description,
               status, approvedAmount?, decisionComment?, decidedAt?, claim?: MdfClaim, history: MdfEvent[] (oldest first) }
MdfBalance = { year, accrualPercent, purchases, accrued, committed, claimed, available, expiresOn: "YYYY-12-31", daysToExpiry }
MdfOverview = { balance: MdfBalance, requests: MdfRequest[] (newest first) }
MdfRequestDetail = { request: MdfRequest, balance: MdfBalance, creditNoteOnAccount: boolean }
```
Submitting checks (mock rules), run only when `submit` is true (a draft is not checked and reserves nothing), each
409: `mdf_date_past` (planned date before today), `mdf_date_after_expiry` (after the fund's year end),
`mdf_over_available` (amount above `available`; `data.available` carries it). A claim above the approved amount is
`mdf_over_approved` 409 with `data.approved`. `committed` = submitted amounts + approved amounts of pre-approved
and claimed requests; `claimed` = paid claims; `available` = accrued − committed − claimed, never below 0.
Emails: request submitted and claim submitted (Dithari staff); decided (`mdf_request_decided`,
`mdf_claim_decided`: owners + buyers + the creator).

### Admin `/api/admin/distributor-mdf` (read: view or programme; write: `distributor:programme`; a claim decision: approving needs `distributor:payments`, rejecting `distributor:programme`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/requests?companyId=&status=` | | `AdminMdfRequest[]` (drafts are never shown) |
| GET | `/requests/{id}` | | `AdminMdfRequest` |
| POST | `/requests/{id}/decision` | `{ decision: "pre_approved"\|"declined", comment?: string (≤1000; required to decline), approvedAmount?: number (≤ amount; default amount) }` | `AdminMdfRequest` |
| POST | `/requests/{id}/claim/decision` | `{ decision: "approved"\|"rejected", reason?: string (≤1000; required to reject) }` | `AdminMdfRequest` (approved: credit note for `actualAmount`) |
| GET | `/requests/{id}/proofs/{fileId}/url` | | `{ url, expiresAt }` |
| GET | `/balance?companyId=` | | `MdfBalance` |

`AdminMdfRequest` = `MdfRequest` + `{ company: { id, name, countryCode }, balance: MdfBalance }`. The claim
decision accepts SUPERADMIN, `distributor:programme` or `distributor:payments`, then checks the decision:
approving pays money out and needs `distributor:payments`, rejecting needs `distributor:programme` (`forbidden`
403 otherwise). Errors: `final_status` 409, `reason_required` 400, `invalid_input` 400.

## 6. Agreement

### Distributor (`agreement.view`: owner, finance)
| Method | Path | Body | `data` | Errors |
|---|---|---|---|---|
| GET | `/api/distributor/agreement` | | `AgreementView` or `null` (none recorded yet) | |
| POST | `/api/distributor/agreement/requests` | `{ kind: "renewal"\|"amendment", subject (5–120), message (10–4000) }` | `TicketView` (201): a support ticket, category `account_agreement`, link `{ kind: "agreement", id: <the agreement's number, a string such as "DA-2025-0147"> }` | `agreement_not_found` 404 (also needs `support.use`) |
| GET | `/api/distributor/agreement/files/{fileId}/url` | | `{ url, expiresAt }` (the signed PDF or an amendment's file) | |

```
Agreement = { number, signedAt: string|null, signedFile: StoredFile|null, territory: string[] (alpha-2),
  exclusivity: { [category]: "exclusive"|"non_exclusive" }, brands: string[], categories: string[],
  startDate, endDate, renewalTermMonths, noticeDays, annualCommitment, paymentTermsNote: string|null,
  contacts: [{ role: "account_manager"|"finance", name, email, phone }],
  amendments: [{ id: "AMD-01", effectiveDate, title, summary, file?: StoredFile }] (newest first),
  requests: [{ ticketId: "SUP-…", kind, at, by }] (newest first) }
AgreementView = { agreement, paymentTerms: { termDays, creditLimit } (the account's credit terms, as at checkout),
  renewal: { renewsOn, noticeDeadline, daysToNotice, daysToEnd }, commitment: { year, amount, purchases, percent, remaining, yearEnd, daysLeft } }
```
Differences from the TS type: categories and brands are ERPNext item groups and brands (free text);
`signedFile` is null until Dithari uploads the PDF; `paymentTermsNote` is new (free text from Dithari).

### Admin `/api/admin/distributor-agreements` (read: view or programme; write: `distributor:programme`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?companyId=` | | `AdminAgreement[]` |
| GET | `/{companyId}` | | `AdminAgreement` (`agreement_not_found` 404) |
| PUT | `/{companyId}` | `AgreementInput` | `AdminAgreement` (creates or replaces the terms; amendments and files stay) |
| POST | `/{companyId}/signed-file` | multipart `file` (PDF ≤ 10 MB) | `AdminAgreement` |
| POST | `/{companyId}/amendments` | `{ effectiveDate, title (3–120), summary (3–2000) }` | `AdminAgreement` (201; id `AMD-NN`, next number) |
| PUT | `/{companyId}/amendments/{amendmentId}` | same | `AdminAgreement` |
| DELETE | `/{companyId}/amendments/{amendmentId}` | | `AdminAgreement` |
| POST | `/{companyId}/amendments/{amendmentId}/file` | multipart `file` (PDF) | `AdminAgreement` |
| GET | `/{companyId}/files/{fileId}/url` | | `{ url, expiresAt }` |

```
AgreementInput = { number (3–40, [A-Za-z0-9-/], starting with a letter or digit), signedAt?: ISO instant|null,
  territory: string[] (1–30 alpha-2),
  exclusivity: { [category]: "exclusive"|"non_exclusive" } (≤50; each name ≤140), brands: string[] (≤100; each ≤140),
  categories: string[] (≤50; each ≤140), startDate, endDate (after start), renewalTermMonths (0–120), noticeDays (0–365),
  annualCommitment (0 – 1,000,000,000, 2 dp), paymentTermsNote?: string (≤500),
  contacts: [{ role, name (2–80), email (valid, ≤160), phone (^\+?[0-9][0-9 ()-]{6,19}$) }] (0–10) }
AdminAgreement = { company: { id, name, countryCode }, agreement: Agreement, view: AgreementView }
```
Errors: `company_not_found` 400 (an unknown company), `agreement_number_taken` 409, `territory_invalid` 400,
`amendment_not_found` 404, `document_type` 400 (not a PDF), `document_size` 400, `invalid_input` 400 (`field`).

## 7. Compliance documents

Kinds: `trade_licence`, `vat_certificate`, `insurance_certificate`, `signatory_id`, `bank_letter`, `code_of_conduct`.
The list always has all six (missing ones as `missing`).

### Distributor (`documents.manage`: owner)
| Method | Path | Body | `data` | Errors |
|---|---|---|---|---|
| GET | `/api/distributor/compliance-documents` | | `ComplianceDocumentView[]` (the six kinds, in that order) | |
| POST | `/api/distributor/compliance-documents/{kind}` | `{ file: { id: uuid }, expiresOn: "YYYY-MM-DD" }` | `ComplianceDocumentView` | `document_kind_invalid` 404, `document_expiry_past` 400 (not after today), `file_invalid`, `invalid_input` |
| GET | `/api/distributor/compliance-documents/{kind}/files/{fileId}/url` | | `{ url, expiresAt }` (the current or the previous approved copy) | |

```
ComplianceReviewStatus = "missing"|"under_review"|"approved"|"rejected"
DocumentState = ComplianceReviewStatus | "expiring" | "expired"
ComplianceDocumentView = { kind, status, file?: StoredFile, expiresOn?, uploadedAt?, uploadedBy?, reviewedAt?, reason?,
  previous?: { file: StoredFile, expiresOn, approvedAt }, history: [{ status, at, by ("dithari"), note? }] (oldest first),
  state: DocumentState, daysToExpiry: int|null, previousState: "approved"|"expiring"|"expired"|null }
```
`remindedFor` is not sent. An upload replacing an approved document keeps that copy as `previous` until the new one
is decided. `expiring` = approved and expiring within `DISTRIBUTOR_DOCUMENT_EXPIRY_WARNING_DAYS` (30).
Job (daily, 09:00 Dubai): `document_expiry` once per document per state and expiry date (owners; Dithari staff for
expired). Emails: uploaded (staff), reviewed (`document_reviewed`, owners).

### Admin `/api/admin/distributor-documents` (read: view or programme; write: `distributor:programme`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?companyId=&state=` | | `AdminComplianceDocument[]` (`state` filters, e.g. `under_review`, `expired`; without `companyId` the stored documents of every company, last updated first, at most 500) |
| GET | `/{companyId}` | | `AdminComplianceDocument[]` (all six kinds) |
| POST | `/{companyId}/{kind}/review` | `{ decision: "approved"\|"rejected", reason?: string (≤1000; required to reject) }` | `AdminComplianceDocument` |
| GET | `/{companyId}/{kind}/files/{fileId}/url` | | `{ url, expiresAt }` |

`AdminComplianceDocument` = `ComplianceDocumentView` + `{ company: { id, name, countryCode } }`. Errors: `final_status` 409
(not under review), `reason_required` 400, `company_not_found` 400 (an unknown `companyId`).

## 8. Support tickets

### Distributor (`support.use`: all roles; tickets are shared by the whole company)
| Method | Path | Body | `data` | Errors |
|---|---|---|---|---|
| GET | `/api/distributor/support/tickets?status=` | | `TicketView[]` (last updated first) | |
| GET | `/api/distributor/support/tickets/{id}` | | `TicketView` | |
| POST | `/api/distributor/support/tickets` | `NewTicketInput` | `TicketView` (201) | `link_not_found` 404, `invalid_input`, `file_invalid`, `proof_too_many` (> 3 attachments), `rate_limited` 429 (20 new tickets an hour per company) |
| POST | `/api/distributor/support/tickets/{id}/messages` | `{ body (2–4000), attachments: [{ id }] (0–3) }` | `TicketView` (status back to open) | `ticket_closed` 409, `ticket_resolved` 409 (reopen instead), `invalid_input` (`field: body`), `file_invalid`, `proof_too_many` (> 3 attachments) |
| POST | `/api/distributor/support/tickets/{id}/reopen` | same | `TicketView` | `ticket_reopen_window` 409 (closed), `final_status` 409 (not resolved), `invalid_input`, `file_invalid`, `proof_too_many` |
| POST | `/api/distributor/support/tickets/{id}/close` | | `TicketView` | `final_status` 409 |
| GET | `/api/distributor/support/tickets/{id}/attachments/{fileId}/url` | | `{ url, expiresAt }` | |

```
TicketCategory = "order"|"payment"|"shipment"|"return_rma"|"product_technical"|"account_agreement"|"other"
TicketPriority = "low"|"normal"|"high"|"urgent";  TicketStatus = "open"|"waiting_on_you"|"resolved"|"closed"
TicketLink = { kind: "order"|"invoice"|"shipment"|"payment"|"agreement", id: string (^[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}$) }
NewTicketInput = { category, priority, subject (5–120), body (10–4000), link?: TicketLink, attachments: [{ id }] (0–3) }
TicketMessage = { id: uuid, at, from: "distributor"|"dithari", authorName, body, attachments: StoredFile[] }
TicketView = { id: "SUP-…", uuid, createdAt, updatedAt, createdBy: { memberId, name }, category, priority, subject, link?,
  status, messages: TicketMessage[] (oldest first), history: [{ status, at, by }], resolvedAt?, closedAt?,
  response: { hours, dueAt: string|null, overdue: boolean, firstResponseHours: number|null }, reopenUntil: string|null }
```
Link check: an order (`DO-…` or its uuid) or invoice (`INV-…`) must be the company's; a shipment is a shipment id
(uuid) of one of its orders; a payment is a bank transfer (`BT-…`) or card payment (`pi_…`) of the company; the
agreement link is set by section 6 only. Response targets from `DISTRIBUTOR_SUPPORT_RESPONSE_HOURS` (default
`urgent:4,high:8,normal:24,low:48`), counted from the distributor's first unanswered message. Resolved tickets
close by themselves after `DISTRIBUTOR_SUPPORT_REOPEN_DAYS` (7) (hourly job). Emails: new ticket and distributor
replies (Dithari support addresses, and the assignee); Dithari's reply or resolution (`support_updated`: the
ticket's creator and owners).

### Admin `/api/admin/distributor-support` (read: view or support; write: `distributor:support`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/tickets?status=&companyId=&priority=&assignee=me\|unassigned\|<userId>&overdue=true&q=` | | `AdminTicketView[]` (last updated first, max 500; `q` matches the ticket number and the subject only) |
| GET | `/tickets/{id}` | | `AdminTicketView` |
| POST | `/tickets/{id}/reply` | `{ body (2–4000), attachments?: [{ id }] (0–3, uploaded by staff) }` | `AdminTicketView` (status `waiting_on_you`) |
| POST | `/tickets/{id}/resolve` | `{ body?: string (≤4000) }` (optional last message) | `AdminTicketView` |
| POST | `/tickets/{id}/assign` | `{ assigneeUserId: uuid\|null }` | `AdminTicketView` |
| GET | `/tickets/{id}/attachments/{fileId}/url` | | `{ url, expiresAt }` |
| GET | `/assignees` | | `[{ userId, name }]` (staff holding `distributor:support`, and superadmins) |

`AdminTicketView` = `TicketView` + `{ company: { id, name, countryCode }, assignee: { userId, name }|null }`. Errors:
`final_status` 409 (reply/resolve a resolved or closed ticket), `message_required` 400, `assignee_invalid` 400.
Staff attachments: `POST /api/admin/distributor-programme/files` (section 9) with purpose `support_attachment`.

## 9. Programme summary, settings and files

| Method | Path | Action | Body | `data` |
|---|---|---|---|---|
| GET | `/api/distributor/programme/summary` | any role | | `ProgrammeSummary` |
| GET | `/api/distributor/programme/config` | any role | | `ProgrammeConfig` |
| POST | `/api/distributor/programme/files` | by purpose: `mdf_proof` → `mdf.manage`, `compliance_document` → `documents.manage`, `support_attachment` → `support.use` | multipart: part `file`, field `purpose` | `StoredFile` (201) |
| POST | `/api/admin/distributor-programme/files` | `distributor:programme` (agreement files are uploaded on their own endpoints) or `distributor:support` | multipart: `file`, `companyId`, `purpose=support_attachment` | `StoredFile` (201) |
| GET | `/api/admin/distributor-programme/config` | `distributor:view`, `distributor:programme` or `distributor:support` | | `ProgrammeConfig` |

Upload errors: `document_type` 400, `document_size` 400, `invalid_input` (`field: purpose`), `upload_limit` 429
(60 uploads an hour per company).

```
ProgrammeSummary = {
  target: { quarterId, quarter, year, target, purchases, achievementPercent, projectedPercent, projectedRatePercent,
            projectedRebate, neededForNextTier, nextTierFromPercent: number|null, daysLeft } | null,  // null: no target, or no targets.view
  rebateAwaitingPayment: number,                                    // 0 without targets.view
  mdf: { year, available, accrued, committed, expiresOn, daysToExpiry } | null,          // null without mdf.manage
  documents: { expired: kind[], expiring: kind[], actionNeeded: kind[], underReview: int } | null,   // null without documents.manage
  support: { waitingOnYou, open, overdue },
  agreement: { number, endDate, noticeDeadline, daysToRenewalNotice } | null    // null: none recorded, or no agreement.view
}
ProgrammeConfig = { currency, rebateTiers: RebateTier[], mdfAccrualPercent, mdfMaxProofs: 5, documentExpiryWarningDays,
  supportResponseHours: { urgent, high, normal, low }, supportReopenDays, supportMaxAttachments: 3, leadResponseHours,
  leadDueSoonHours: 6, sellOutDueDay, sellOutCorrectionDays: 5, sellOutReminderDays: 7 }
```
Differences from the TS type: `mdf`, `documents` and `agreement` can be null, as noted.

## 10. Credit notes and notifications (shared with part A)

- **Payouts are credit notes on the account's own ledger** (part A's, [API-A.md](API-A.md) sections 5 and 12). A
  settled rebate and an approved MDF claim are each paid as one credit note `CN-YYMMDD-NNNN` through
  `ProgrammeCreditNotes`, implemented by `billing/AccountProgrammeCreditNotes` inside the settlement's own
  transaction (the payout and its note commit together). The note is left as credit on the account (not applied to
  an invoice); an owner or a finance member can apply it to open invoices like any other note
  (`POST /api/distributor/credit-notes/{id}/apply`). It is listed in `GET /api/distributor/credit-notes` and on the
  statement (and counts in `Statement.availableCredit`), with `source` `rebate` or `mdf`:
  - a rebate's `sourceRef` is stored as `<companyId>/<YYYY-Qn>`, because references are unique across companies,
    and shown as `YYYY-Qn` in the credit-note list and on the statement (`DistributorCreditNote.displayRef`);
  - an MDF payout's `sourceRef` is its request number (`MDF-…`).

  `RebatePayout.creditNoteId` and `MdfClaim.creditNoteId` carry the note's number; `payoutOnAccount` and
  `creditNoteOnAccount` say whether it is on the account. The payout is announced by `rebate_settled` or
  `mdf_claim_decided` (email and in-app), not by `credit_note_issued`. Part B keeps no ledger of its own: V90
  creates no credit-note table.
- **In-app notifications.** Every event of this part is published after its change commits as a Spring event
  `DistributorNotice { companyId, roles, memberIds, event, params, href }` (`programme/notice/ProgrammeNotices`).
  `notification/ProgrammeNoticeFeed` (an `@EventListener`) stores it in part A's feed through
  `DistributorNotifier.deliver`, in a transaction of its own that never throws, so a feed problem cannot undo or
  fail the change. Recipients: the company's active members holding one of `roles`, plus `memberIds`. Event names
  and params follow the dashboard's `notifications/types.ts` and `en.json` templates; API-A section 9 lists them
  with their links and recipients.
- **Email preferences.** This part's team emails (`programme/ProgrammeMailer`) go to the same people as the in-app
  entry, minus the members who turned that event's email off in the notification preferences
  (`DistributorNotifier.keepingEmail`). The in-app entry always arrives. Emails to Dithari staff (a lead declined or
  overdue, a sell-out report submitted, an MDF request or claim submitted, a document uploaded or expired, a ticket
  opened, replied to by the distributor or overdue) and the reseller invite are not preference-controlled. `reseller_joined` is in-app
  only.

## Changelog
- Checked against the merged code on 29 Nov 2026 (documentation only): section 0 notes that percentages are plain
  numbers (`5`, not `5.00`), that team emails follow each member's email preferences, which path ids are UUID-only
  and how admin answers name the distributor; section 1: `member_not_found` is a 404, the 50-invite cap counts
  resellers created from leads, and the admin list's `companyId` errors; section 2: a `companyId` in the admin
  PATCH body is ignored; section 3: an empty file is `document_type` but invalid UTF-8 is `csv_invalid`
  (`encoding`), the import answers `period_invalid`, a left-out `uploadId` clears the report's CSV, and draft and
  submit answer `file_invalid`; section 5: the fund checks are 409s run only on submit, with `available` and
  `approved` details, and rejecting a claim now needs `distributor:programme` (approving still needs
  `distributor:payments`); section 6: the change-request link id is the agreement's number as text, the
  `AgreementInput` limits, amendments answer 201, `company_not_found`; section 7: the admin list without
  `companyId` stops at 500 rows; section 8: reply and reopen also answer `invalid_input`, `file_invalid` and
  `proof_too_many`, and the admin `q` matches the number and subject only; section 10 rewritten for the merged
  ledger and feed; `|` inside table cells is escaped so every table renders.
- Draft 3 (29 Nov 2026, merged with parts A and C): `AdminLead` names the assigned distributor `distributor`
  (it was a second `company` key, which overwrote the lead's business name in the browser), and its assignments
  carry `respondBy` and `status`. The admin reseller list (`GET /api/admin/distributor-resellers?companyId=`) is
  now documented (section 1), and its rows name their distributor `distributor` too. Rebate and MDF credit notes are issued on part A's
  ledger: they are listed in `GET /api/distributor/credit-notes` and on the statement (a rebate's reference shows as
  its quarter), and B's own `distributor_programme_credit_notes` table is gone from V90.
- Draft 2 (29 Nov 2026, implemented): the admin settings moved from `/api/admin/distributor-targets/config` to
  `/api/admin/distributor-programme/config`; file references ignore extra fields (section 0); reseller list rows
  carry empty `notes`/`history`; `POST /resellers` answers the full reseller (with its "invited" event);
  `GET /api/admin/distributor-targets/rebates` also takes `status=no_rebate`; new tickets are capped at 20 an hour
  per company (`rate_limited` 429).
- Draft 1 (29 Nov 2026, 20:40): first version, designed before implementation.
