# Distributor backend API: checkpoint 1 contract

> **Later documents extend this contract** (all in this folder, see [README.md](README.md)):
> [API-A.md](API-A.md) (checkpoint 2, part A: commerce; its section 0 lists what changed for the endpoints
> below), [API-B.md](API-B.md) (part B: programme and network) and [API-C.md](API-C.md) (part C: the supplier
> 2FA reset, push tokens and Dithari texts). Section 0 below applies to API-A and API-B too. Section 6 is partly
> superseded by API-A; it says so where it applies.

Status: **implemented**, checked against the merged code on 29 Nov 2026. Implemented in this repository: package
`com.buyology.ecommerce.distributor`, migrations V80–V83. Production base URL: `https://api.buyology.online`.
Paths, field names, enum values and error codes below are what the code does. Changes are listed in the
Changelog at the end.

## 0. Conventions

- **Envelope.** Every JSON response is `{ "statusCode": int, "message": string, "data": T | null }`.
- **Errors** from distributor and admin-distributor endpoints carry a machine code in `data`:
  `{ "statusCode": 409, "message": "human text", "data": { "code": "insufficient_stock", ...details } }`.
  Codes reuse the distributor dashboard's `errors.*` keys where one exists. Details per code are listed.
  Generic codes any endpoint may return: `forbidden` (403: role not allowed, not a member, or not your
  approval), `not_found` (404, also for another company's id), `invalid_input` (400, with `field`),
  `company_suspended` (403), `member_disabled` (403), `concurrent_update` (409: someone changed the same
  record at the same moment; reload and retry).
- **Unauthenticated** requests (no token, expired token, a token of the wrong audience) get Spring
  Security's **empty 403** (no JSON body). Refresh once, then retry. A request that is authenticated but
  forbidden by method security (for example a staff token on a distributor endpoint) gets
  `{statusCode:403, message, data:null}` with no code.
- **Money**: JSON numbers, 2 decimals, in `currency` (default `USD`). Rates are fractions (`vatRate: 0.05`).
  The server prices everything; prices sent by a client are never read.
- **Times**: ISO-8601 UTC (`2026-11-29T12:00:00Z`). Plain dates: `YYYY-MM-DD`.
- **Ids.** Documents use their human number as `id` and also carry `uuid`: orders `DO-YYMMDD-NNNN`,
  invoices `INV-…`, bank transfers `BT-…`, approval requests `APR-…`, receipts `RCPT-…` (the number's date
  is the Dubai day; the counter is global, so it can have more than 4 digits). Paths accept the number or
  the UUID. Members, warehouses, catalog items, packages, store listings and files use UUID strings.
- **Null fields.** Order, shipment, approval, transfer, card-payment and address objects omit fields that
  are null (`@JsonInclude(NON_NULL)`); the others send `null`. An address with nothing in it is `{}`, not
  `null`. `AdminOrder`'s own fields (`company`, `stockPushedAt`, `stockPushError`, `erp`) send `null`.
- **Unknown request fields.** The app's ObjectMapper keeps Jackson's `FAIL_ON_UNKNOWN_PROPERTIES`: a body
  with a field the record does not have is refused with `400 "Malformed or unreadable request body"`
  (`data: null`, no code). Only these bodies ignore unknown fields: sign-in, set-password, team/member
  invite, `CompanyInput` (not its nested `address` and `owner`), `CheckoutInput` and its lines and
  `shipTo`, `BankTransferInput` and its proofs, and the payment-intent body. Every other body (the MFA
  steps included) must carry only the fields listed here. Checkpoint 2's bodies: API-A section 0 and API-B
  section 0.
- **Path ids.** Members, warehouses, catalog products, packages, store listings, files and companies are
  UUID path variables: anything else answers `400 "Invalid value … for parameter …"` (no code), not 404.
  Checkpoint 2 adds store orders, saved carts, notifications and return photos (`{fileId}`) to these (API-A
  section 0), and part B's resellers, files and admin `{companyId}` segments (API-B section 0).
- **Roles**: `owner`, `buyer`, `finance`, `logistics`. Each endpoint names the action it needs, from the
  dashboard's `src/lib/account/permissions.ts` (enforced on the server by `DistributorAction`). Backend
  additions to the matrix: `store.view` (all roles) and `store.manage` (owner, buyer); the dashboard's
  `permissions.ts` has them too.
- **Company scope.** Every `/api/distributor/**` call answers for the caller's own company only; another
  company's ids answer `404 not_found`.
- **Rate limits.** `/api/distributor/auth/**` is in the credential tier (5 requests/min/IP).
  `/api/distributor/**` has a per-member budget of 300/min. A 429 body is
  `{success:false, message, retryAfterSeconds}` with a `Retry-After` header.

## 1. Sign-in and sessions (distributor dashboard)

Distributor members are privileged accounts: Google Authenticator 2FA applies when `MFA_ENABLED=true`.
Their sessions are separate from the Dithari staff dashboard's:

- Send **`X-Client-Type: distributor`** on every call: sign-in, MFA steps, refresh, logout, API calls.
- The browser `Origin` must be a distributor origin: `https://distributor.dithari.com` by default
  (`DISTRIBUTOR_ALLOWED_ORIGINS`; blank = that default plus the origin of `DISTRIBUTOR_DASHBOARD_URL`).
  A request from another origin gets `403` ("Distributor sessions are only available from the distributor
  dashboard"). Requests with no Origin (curl, server-side) are not origin-checked.
- The refresh token is the HttpOnly cookie **`refresh_token_distributor`** (`Path=/auth/refresh`,
  `SameSite=None; Secure`). Send `credentials: "include"` on sign-in, set-password, MFA, refresh and
  logout only. Sessions last at most `DASHBOARD_SESSION_MAX_HOURS` (12 h) whatever the refreshes.
- The API host must allow the dashboard origin for CORS: `https://distributor.dithari.com` has to be in
  `CORS_ALLOWED_ORIGINS` (it is not built in). `X-Client-Type` is already an allowed header.
- distributor.dithari.com and api.buyology.online are different sites, so the refresh cookie is a
  third-party cookie there: Safari (and Chrome with third-party cookies blocked) drops it, and a reload
  then means signing in again. Serving the same backend under a dithari.com host (for example
  api.dithari.com) makes it a same-site cookie; no backend change is needed for that.
- A distributor account never gets a staff (`dashboard`) session and a staff account never a distributor
  one: `403` on sign-in, and a token of the other audience is treated as no token.

| Method | Path | Auth | Body | `data` |
|---|---|---|---|---|
| POST | `/api/distributor/auth/signin` | public | `{ email, password }` | `SignInData` |
| POST | `/auth/mfa/enroll/start` | MFA ticket | `{ mfaToken }` | `{ qrDataUri, secret, issuer, account }` (the existing `MfaEnrollStartResponse`; `qrDataUri` is a `data:image/png;base64,…` URI, `account` the email shown in the app) |
| POST | `/auth/mfa/enroll/confirm` | MFA ticket | `{ mfaToken, code }` | `SignInData` with `recoveryCodes` |
| POST | `/auth/mfa/verify` | MFA ticket | `{ mfaToken, code }` | `SignInData` |
| POST | `/auth/refresh` | cookie | none | `{ accessToken, expiresIn }` |
| POST | `/auth/refresh/logout` | cookie | none | `null` (clears the cookie) |
| GET | `/api/distributor/auth/validate-token?token=` | public | none | `InviteDetails` |
| POST | `/api/distributor/auth/set-password` | public | `{ token, password, confirmedPassword }` | `SignInData` (usually the 2FA setup challenge) |
| POST | `/auth/forgot-password`, `/auth/reset-password` | public | existing | existing (type the email in lower case) |

`SignInData` = `{ accessToken?: string, expiresIn?: number (s), mfaRequired?: boolean, mfaSetupRequired?: boolean,
mfaToken?: string, recoveryCodes?: string[] }` (the existing `SignInResponse`). While 2FA is pending,
`accessToken` is absent and `mfaToken` is set; finish with the `/auth/mfa/*` steps.

`InviteDetails` = `{ valid: true, email, name, companyName, role: Role, expiresAt }`.

Sign-in errors (no `data.code`; from the shared sign-in rules): `400` "Email and password are required",
`401` "Invalid credentials" (wrong email or password, or an invite not yet accepted), `403` "This sign-in is
for distributor accounts only." / "This team member account is not active." / company suspended / wrong
origin or audience, `429` locked out after repeated failures.
Set-password and validate errors (`data.code`): `password_invalid` 400 (the backend `PasswordPolicy`: 8+
characters with upper case, lower case and a digit), `password_mismatch` 400, `invite_invalid` 404 (unknown,
used or replaced link), `invite_expired` 410, `company_suspended` 403.

The invite email links to **`{DISTRIBUTOR_DASHBOARD_URL}/set-password?token=…`** (single use, 72 h; a resend
replaces it). The dashboard serves that page.

## 2. Session, account and team

### GET `/api/distributor/session` (any role)
```
data = {
  account: Account,
  member: TeamMember,          // the caller
  members: TeamMember[],       // the whole team, invited and disabled members included
  permissions: string[]        // the actions the caller's role allows, in permissions.ts spelling (+ store.view, store.manage)
}
Account = {
  id: uuid,
  application: { companyName, tradeLicenseNumber, tradeLicenseExpiry: "YYYY-MM-DD"|null, taxId, ownerName, ownerEmail,
                 ownerPhone: null, contactName, contactEmail, contactPhone, address: OrderAddress },
  status: "approved",          // always: a suspended company cannot sign in
  statusReason: null, statusHistory: [{ status: "approved", at }],
  documents: [], priceTier: "standard", contractPrices: [],          // checkpoint 2
  credit: { terms: "net30", termDays: 30, limit: number },          // terms = "net" + termDays
  countryCode: "IND", countryName: "India", currency: "USD",
  store: { id, name, slug, countryCode, currency } | null,           // the region store (currency = the store country's)
  accountStatus: "active"
}
TeamMember = { id: uuid, name, email, role: "owner"|"buyer"|"finance"|"logistics", status: "invited"|"active"|"disabled",
               invitedAt, lastInviteSentAt, joinedAt, approvalLimit: number|null }   // approvalLimit only for buyers
OrderAddress = { line1, line2?, city, region, postalCode?, country }                // absent fields were empty
```
### GET `/api/distributor/account` (any role) → `Account`

### Team
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| GET | `/api/distributor/team/members` | any role | | `TeamMember[]` | |
| POST | `/api/distributor/team/invites` | `team.manage` | `{ name, email, role }` | `TeamMember` (201) | `invalid_input` (`field`: name/email/role), `member_exists` 409, `email_taken` 409 (the email already has a Dithari login or belongs to another distributor) |
| POST | `/api/distributor/team/invites/{memberId}/resend` | `team.manage` | | `TeamMember` | `not_invited` 409, `invite_cooldown` 429 (once a minute), `member_not_found` 404 |
| DELETE | `/api/distributor/team/invites/{memberId}` | `team.manage` | | `null` | `not_invited` 409 |
| PUT | `/api/distributor/team/members/{memberId}/role` | `team.manage` | `{ role }` | `TeamMember` | `last_owner` 409 |
| PUT | `/api/distributor/team/members/{memberId}/approval-limit` | `team.manage` | `{ approvalLimit: number\|null }` | `TeamMember` | `approval_limit_role` 409, `approval_limit_invalid` 400 (0–10,000,000, 2 dp) |
| DELETE | `/api/distributor/team/members/{memberId}` | `team.manage` | | `null` | `last_owner` 409, `cannot_remove_self` 409 |

Inviting a removed (`disabled`) member of the same company again reinstates them. Removing a member
suspends their login and ends all of their sessions at once.

## 3. Catalog and packages (action `catalog.view`: all roles)

### GET `/api/distributor/catalog/products?search=&category=&brand=&sort=&limit=`
`sort`: `featured` (default; name order) | `price-asc` | `price-desc` | `name-asc` | `stock-desc`.
`category`/`brand` match the ERPNext item group / brand exactly (case-insensitive). `limit` default 500, max 1000.
```
data = Product[]
Product = { id: uuid, sku: string (ERPNext item_code), name, brand: string|null, category: string|null (ERPNext item group),
  grade: null, image: string|null (absolute URL), summary: string|null, specs: {}, warrantyMonths: null,
  stock: int,      // units orderable now = ERPNext stock in the distributor warehouses − units on open distributor orders
  moq: int, priceTiers: [{ minQty: 1, unitPrice }], unitPrice: number, currency: "USD", uom: string|null }
```
Only items Dithari offers singly are listed (not hidden, not disabled or deleted in ERPNext, and priced).
Out-of-stock items are listed with `stock: 0`. Differences from the TS type: `brand` and `category` are free
text, `grade` and `warrantyMonths` are null, a single price tier.

### GET `/api/distributor/catalog/products/{id}` → `Product` (404 `not_found` when not offered)

### GET `/api/distributor/catalog/packages?featured=true` → `PackageDetails[]`
Only packages offered to this company: published, inside their window, eligible by company or country.
```
PackageDetails = { id: uuid, sku: string (package code, e.g. PKG-7Q2M9X), name, summary: string|null, image: string|null,
  items: [{ productId: uuid|null, sku, name, quantity }],
  price: number, currency, stock: int (packages the ERPNext stock covers now), warrantyMonths: int|null, featured: boolean,
  contents: [{ product: Product|null, quantity, separateUnitPrice: number|null, separateTotal: number|null }],
  totalUnits: int, deviceUnits: int (= totalUnits), pricePerDevice: number|null,
  separatePrice: number|null, savings: number|null, savingsRate: number|null (0.08 = 8%),
  availableFrom: string|null, availableUntil: string|null, maxPerDistributor: int|null,
  orderedByYou: int, remainingForYou: int|null,
  buyable: boolean, unavailableReason: null|"out_of_stock"|"limit_reached"|"item_unavailable" }
```
### GET `/api/distributor/catalog/packages/{id}` → `PackageDetails`

## 4. Warehouses (ship-to addresses). Read: any role. Write: `warehouses.manage` (owner, logistics)
| Method | Path | Body | `data` | Errors |
|---|---|---|---|---|
| GET | `/api/distributor/warehouses` | | `Warehouse[]` (default first) | |
| GET | `/api/distributor/warehouses/{id}` | | `Warehouse` | |
| POST | `/api/distributor/warehouses` | `WarehouseInput` | `Warehouse` (201) | `warehouse_invalid` 400 (`field`), `warehouse_code_taken` 409 |
| PUT | `/api/distributor/warehouses/{id}` | `WarehouseInput` | `Warehouse` | same |
| POST | `/api/distributor/warehouses/{id}/default` | | `Warehouse` | |
| DELETE | `/api/distributor/warehouses/{id}` | | `null` | `warehouse_in_use` 409 (an order not yet delivered ships there) |

`Warehouse` = `{ id, name, code, address: OrderAddress, contactName, contactPhone, receivingHours, notes: string|null,
isDefault: boolean, createdAt, updatedAt }`. `WarehouseInput` = `{ name, code, address: { line1, line2?, city, region,
postalCode?, country }, contactName, contactPhone, receivingHours, notes?, isDefault }`. Rules = the dashboard's
`warehouses/schema.ts`: name ≤80, code 2–16 `[A-Za-z0-9-]` (stored upper case, unique per company), line1/line2 ≤120,
city/region/country ≤80, postalCode ≤20, contactName ≤80, contactPhone `^\+?[0-9 ()-]{7,20}$`, receivingHours ≤80,
notes ≤300. `field` names: `name`, `code`, `address`, `address.line1`, …, `contactPhone`. The first warehouse
becomes the default; exactly one default; `isDefault: false` on the current default is ignored.

## 5. Checkout, orders and approvals

### `CheckoutInput` (quote, order and approval request)
```
{ lines: [{ kind: "product"|"package", itemId: uuid, quantity: int (1–100000), key?: string (ignored) }],   // ≤100 lines
  deliveryOption: "standard"|"express"|"freight"|"pickup",
  purchaseOrder: string (1–40), notes?: string (≤500),
  incoterm: "EXW"|"FCA"|"DAP"|"DDP",
  shipTo?: { warehouseId: uuid },            // required unless deliveryOption = "pickup" (collect)
  requestedDeliveryDate?: "YYYY-MM-DD",      // ≥ 2 business days (Mon–Fri) after today in Dubai, ≤ 180 days ahead
  allowPartialShipments?: boolean,
  paymentMethod: "card"|"bank_transfer"|"account" }
```
Ignored when sent: `customer`, `billingAddress`, `shippingAddress`, `totals`, any line price. The customer and
billing address come from the company record; the shipping address from the warehouse. Duplicate lines are added
together.

Pricing: product = admin override, else the ERPNext price list `DISTRIBUTOR_ERP_PRICE_LIST` (only a rate in the
buying currency), else the Item's `standard_rate` (only with `DISTRIBUTOR_ERP_USE_STANDARD_RATE=true`, off by
default because that rate is in ERPNext's company currency). An item with no price is not offered. Package = its
package price. Delivery (USD): standard 49 (3–5 days), express 129 (1–2), freight 390 (4–7), pickup 0. VAT 5% of
goods + delivery. `Totals` = `{ subtotal, shipping, vatRate (fraction), vat, total }`.

Checkout errors (`data.code`, 409 unless noted): `no_items` 400, `po_required` 400, `order_invalid` 400 (`field`:
lines/deliveryOption/incoterm/purchaseOrder/notes/paymentMethod), `ship_to_required` 400, `warehouse_invalid` 400,
`requested_date_invalid` 400, `requested_date_too_soon` 400, `requested_date_too_late` 400, `item_unavailable`
(`itemId`), `moq` (`itemId`, `moq`), `package_unavailable` (`itemId`, `reason`: not_published/not_started/ended/
not_offered/item_unavailable), `package_limit` (`itemId`, `remaining`), `insufficient_stock` (`sku`, `requested`,
`available`; counted per ERPNext item across item and package lines), `card_payments_disabled` (Stripe off),
`account_limit` (credit too low, or no credit limit), `account_overdue` (an invoice over 30 days late),
`approval_required` (`approvalLimit`, `total`).

### POST `/api/distributor/checkout/quote` (`checkout`: owner, buyer)
Body `CheckoutInput`; `purchaseOrder`, `incoterm`, `paymentMethod`, `shipTo` optional here (deliveryOption defaults to
standard). Stock and price problems are listed instead of refused.
```
data = { lines: OrderLine[], totals: Totals, currency, needsApproval: boolean, approvalLimit: number|null,
  deliveryOptions: [{ id, fee, minDays, maxDays }],
  paymentMethods: { card: boolean (Stripe on), bank_transfer: true, account: boolean (credit limit > 0) },
  credit: { limit, used, available },
  problems: [{ code, ...details }] }     // same codes and details as the checkout errors
```

### POST `/api/distributor/orders` (`checkout`) → `Order` (201)
A buyer whose total (VAT included) is above their approval limit gets `409 approval_required`; send the same body to
`POST /api/distributor/approvals`. Initial status: `card` and `bank_transfer` → `awaiting_payment`; `account` →
`placed`. One invoice is issued at once: due now (card), in 7 days (bank transfer), or on the company's terms
(account). A card order is released to `placed` by the Stripe webhook; a bank-transfer order when Dithari approves the
transfer. Unpaid card orders are cancelled after 48 h (`DISTRIBUTOR_CARD_ORDER_EXPIRY_HOURS`).
```
Order = { id: "DO-…", uuid, createdAt, status: OrderStatus, statusHistory: [{ status, at }], placedBy: { memberId, name },
  customer: { companyName, contactName, email, phone, taxId }, billingAddress: OrderAddress, shippingAddress?: OrderAddress,
  deliveryOption, purchaseOrder, notes?, lines: OrderLine[], totals: Totals, currency,
  paymentMethod, payment: { mode: "stripe"|"manual", reference?: string, card?: { brand, last4 } },
  invoiceId: "INV-…", shipments: Shipment[], deliveredAt?, incoterm,
  shipTo?: { warehouseId, name, code, contactName, contactPhone, receivingHours },
  requestedDeliveryDate?, allowPartialShipments: boolean, approval?: OrderApproval,
  amountPaid: number, balanceDue: number, cancelledAt?, cancelReason? }
OrderStatus = "awaiting_payment"|"placed"|"processing"|"shipped"|"delivered"|"cancelled"
OrderLine = { key: "product:<itemId>"|"package:<id>", kind, itemId, sku, name, image?, brand?, category?, unitsPerItem: int,
  quantity, listUnitPrice, unitPrice, lineTotal, contents?: [{ sku, name, quantity }] }   // contents: what one package holds
Shipment = { id, carrier, trackingNumber, items: [{ key, quantity }],
  events: [{ status: "picked_up"|"delivered", at, location }], mode: "parcel"|"freight", origin: "Dithari, Dubai",
  destination?: { warehouseId, name, city, country }, eta?, weightKg?, parcels: [], parcelCount: int,
  proofOfDelivery?: { reference, receivedBy, at } }
OrderApproval = { requestId: "APR-…", requestedBy: { memberId, name }, requestedAt, approvedBy: { memberId, name }, approvedAt, limit }
```
Differences from the TS type: card orders start `awaiting_payment` (the mock charges first); `payment.mode` is
`manual` for bank transfer and account; `parcels` stays empty (the count is `parcelCount`); `grade` is never sent.

### GET `/api/distributor/orders?status=` (`orders.view`: all) → `Order[]` (newest first, max 500)
### GET `/api/distributor/orders/{id}` → `Order`
### POST `/api/distributor/orders/{id}/cancel` (`checkout`) → `Order`
Allowed while `awaiting_payment` or `placed` with nothing paid; the owner may cancel any such order, a buyer only their
own (`forbidden` otherwise). Else `409 cannot_cancel`. The invoice is voided, the stock is released, an unfinished
card payment is cancelled at Stripe.

### Approvals
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| POST | `/api/distributor/approvals` | `checkout` | `CheckoutInput` | `ApprovalRequest` (201) | `approval_not_needed` 409, checkout errors |
| GET | `/api/distributor/approvals?status=pending\|approved\|rejected&mine=true` | any | | `ApprovalRequest[]` | approvers see all (unless `mine=true`), others their own |
| GET | `/api/distributor/approvals/{id}` | approver or requester | | `ApprovalRequest` | `forbidden` |
| POST | `/api/distributor/approvals/{id}/approve` | `orders.approve` (owner, finance) | none | `{ request: ApprovalRequest, order: Order }` | `approval_decided` 409, checkout errors (re-priced and re-checked now) |
| POST | `/api/distributor/approvals/{id}/reject` | `orders.approve` | `{ reason: string (1–500) }` | `ApprovalRequest` | `approval_decided` 409, `reason_required` 400, `reason_too_long` 400 |

```
ApprovalRequest = { id: "APR-…", uuid, createdAt, status: "pending"|"approved"|"rejected", requestedBy: { memberId, name },
  approvalLimit, order: OrderDraft, decidedAt?, decidedBy?: { memberId, name }, rejectionReason?, orderId?: "DO-…" }
OrderDraft = { lines: OrderLine[], totals, deliveryOption, purchaseOrder, notes?, incoterm, shipTo?, requestedDeliveryDate?,
  allowPartialShipments, paymentMethod, customer, billingAddress, shippingAddress? }   // as priced when requested
```
Approving places the order as the requester's, at the prices and stock of that moment (the requested date is not
checked again). For a card request the approver then pays it (`/payments/intents`, purpose `order`).

## 6. Invoices, statement, credit

> **Superseded in part by [API-A.md](API-A.md) sections 0 and 5** (checkpoint 2): `GET /api/distributor/credit-notes`
> returns the company's credit notes (it answered `[]` in checkpoint 1); statement entries can also have
> `type: "credit_note"`, and `Statement` gains `availableCredit`; `InvoicePayment.method` can also be
> `credit_note` (`reference: "CN-…"`). The shapes below include these changes; the credit-note endpoints and
> rules are in API-A section 5.

| Method | Path | Action | `data` |
|---|---|---|---|
| GET | `/api/distributor/invoices?status=open\|paid\|void\|overdue` | `invoices.view` (owner, buyer, finance) | `Invoice[]` (newest first) |
| GET | `/api/distributor/invoices/{id}` | `invoices.view` | `Invoice` |
| GET | `/api/distributor/credit-notes` | `invoices.view` | `CreditNote[]` (API-A section 5; checkpoint 1 answered `[]`) |
| GET | `/api/distributor/statement?from=YYYY-MM-DD&to=YYYY-MM-DD` | `statements.view` (owner, finance) | `Statement` (default: the last 90 days; max 5 years) |
| GET | `/api/distributor/credit` | `credit.view` (owner, finance) | `CreditSummary` |

```
Invoice = { id: "INV-…", uuid, orderId: "DO-…", issuedAt, dueAt, paymentMethod, currency,
  billTo: { companyName, taxId, address: OrderAddress }, lines: [{ sku, name, quantity, unitPrice, lineTotal }], totals,
  payments: InvoicePayment[], status: "open"|"paid"|"void", amountPaid, balance }
InvoicePayment = { id, at, amount, method: "card"|"bank_transfer"|"credit_note" (API-A), reference ("CN-…" for a credit note),
  card?: { brand, last4 }, transferId?: "BT-…" }
Statement = { from, to, openingBalance, entries: [{ date, type: "invoice"|"payment"|"credit_note" (API-A), reference, relatedTo?,
  method?, debit, credit, balance }], closingBalance, aging: { current, days1to30, days31to60, days60plus }, totalDue,
  availableCredit (API-A: what is left on all credit notes) }
CreditSummary = { termDays, limit, used, available, utilisation (0–1), openInvoices: Invoice[], overdueInvoices: Invoice[],
  maxDaysOverdue }
```
"overdue" is computed (open with a balance, past `dueAt`). Credit `used` = unpaid balance of open on-account invoices.
Void invoices (cancelled orders) are left out of statements.

## 7. Payments

### GET `/api/distributor/payments/bank-details` (any role)
`{ bankName, accountName, iban, swift, currency, bankAddress, isTestDetails: boolean }`. Until the owner sets the
`DISTRIBUTOR_BANK_*` settings every field is `""` and `isTestDetails` is `true`: show the test notice and no account.

### GET `/api/distributor/payments/config` (any role)
`{ stripeEnabled: boolean, publishableKey: string|null, currency: "USD", bankTransferDueDays: 7 }`

### Card (Stripe PaymentIntents, created on the server)
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| POST | `/api/distributor/payments/intents` | purpose `invoices`: `invoices.pay` (owner, finance); purpose `order`: `checkout` or `orders.approve` | `{ purpose: "order"\|"invoices", orderRef?: "DO-…", invoiceIds?: ["INV-…"] (1–50) }` | `PaymentIntent` (201) | `card_payments_disabled` 409, `already_paid` 409, `invoice_not_payable` 409 (`invoiceId`), `invalid_input` 400, `invalid_amount` 409, `processing_error` 502, `not_found` |
| GET | `/api/distributor/payments` | `payments.view` (owner, finance) | | `CardPayment[]` | |
| GET | `/api/distributor/payments/{id}` (`pi_…`) | its creator, or `payments.view` | | `CardPayment` | `forbidden`, `not_found` |

```
PaymentIntent = { id: "pi_…", clientSecret, amount, amountMinor, currency, purpose, invoiceIds: ["INV-…"], orderRef?, status,
  createdAt, publishableKey? }
CardPayment = { id: "pi_…", reference: "pi_…", at, amount, currency, status: "pending"|"succeeded"|"failed"|"canceled",
  brand?, last4?, purpose, invoiceIds, orderRef?, failureCode?, paidBy }
```
The amount is the open balance of the invoices, computed by the server (a client `amount` is ignored). A new intent
cancels the unfinished earlier intents for the same invoices. Confirm with Stripe.js (`clientSecret` + publishable
key); the webhook records the payment; then refetch the order or invoices. The client secret is not stored: to retry,
create a new intent.

### Bank transfer with proof
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| POST | `/api/distributor/files` | `invoices.pay` | multipart: part `file`, form field `purpose=bank_transfer_proof` | `StoredFile` (201) | `document_type` 400, `document_size` 400 |
| GET | `/api/distributor/files/{id}/url` | `invoices.pay` or `payments.view` | | `{ url, expiresAt }` (10 min) | |
| POST | `/api/distributor/bank-transfers` (`application/json`) | `invoices.pay` | `BankTransferInput` | `BankTransfer` (201) | below |
| POST | `/api/distributor/bank-transfers` (`multipart/form-data`) | `invoices.pay` | part `data` = JSON `BankTransferInput` without `proofs`; 1–3 parts `files` | `BankTransfer` (201) | below |
| GET | `/api/distributor/bank-transfers?status=` | `invoices.pay` or `payments.view` | | `BankTransfer[]` | |
| GET | `/api/distributor/bank-transfers/{id}` | same | | `BankTransfer` | |
| POST | `/api/distributor/bank-transfers/{id}/withdraw` | `invoices.pay` | | `BankTransfer` | `cannot_withdraw` 409 (only while `submitted`) |
| GET | `/api/distributor/bank-transfers/{id}/proofs/{fileId}/url` | `invoices.pay` or `payments.view` | | `{ url, expiresAt }` | |

```
BankTransferInput = { invoiceIds: ["INV-…"] (1–20), amountSent: number (> 0, ≤ 10,000,000, 2 dp), transferDate: "YYYY-MM-DD"
  (not after today in Dubai, ≤ 365 days old), senderBank (2–120), accountHolder (2–120), bankReference (1–40,
  ^[A-Za-z0-9][A-Za-z0-9 \-/]{3,39}$), proofs: [{ id: uuid }] (1–3, uploaded with /files, not yet used), note? (≤500),
  resubmissionOf?: "BT-…" (a rejected transfer, once) }
BankTransfer = { id: "BT-…", uuid, paymentReference ("INV-…" for one invoice, "PAY-XXXXXXXX" for several, same function as
  the dashboard's paymentReferenceFor), allocations: [{ invoiceId, orderId, amountDue, applied?, balanceAfter? }],
  amountDue, amountSent, currency, transferDate, senderBank, accountHolder, bankReference, proofs: StoredFile[], note?,
  status: "submitted"|"under_review"|"approved"|"rejected"|"withdrawn", submittedAt, submittedBy: { memberId, name },
  history: [{ type: status|"resubmitted", at, by }], decision?: { at, by: "Dithari finance", amountReceived?, unapplied?,
  rejectionReason?, rejectionNote? }, receiptId?: "RCPT-…", resubmissionOf?, resubmittedAs?,
  flags: { duplicateOf?: "BT-…", amount?: "under"|"over" } }
StoredFile = { id: uuid, name, type: "application/pdf"|"image/png"|"image/jpeg", size, uploadedAt }
```
Errors (400 unless noted): `transfer_invoices_required`, `transfer_amount_required`, `transfer_amount_invalid`,
`transfer_amount_too_large`, `transfer_date_required`, `transfer_date_future`, `transfer_date_too_old`,
`transfer_bank_required`, `transfer_holder_required`, `transfer_reference_required`, `transfer_reference_format`,
`transfer_proof_required` (also: a proof id that is unknown, another company's, or already used), `transfer_proof_too_many`,
`transfer_too_long`, `invoice_not_payable` 409 (`invoiceId`), `cannot_resubmit` 409, `document_type`, `document_size`,
`not_found` (an invoice not yours).
Proof files are judged by their bytes (PDF, PNG or JPEG magic numbers; the browser's type and name are ignored), at
most 10 MB, stored privately under `distributor-proofs/<companyId>/`, and only ever handed out as 10-minute presigned
links to that company or to Dithari staff.

## 8. My store (the region store's listings stocked by this company)
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| GET | `/api/distributor/store` | `store.view` (all) | | `{ id, name, slug, countryCode, currency, status }` or `null` (no store linked) | |
| GET | `/api/distributor/store/products` | `store.view` | | `StoreListing[]` | `store_not_configured` 409 |
| PATCH | `/api/distributor/store/products/{id}` | `store.manage` (owner, buyer) | `{ retailPrice?: number (> 0, ≤ 10,000,000, 2 dp), active?: boolean }` | `StoreListing` | `price_required` 409 (switching on with no price), `invalid_input` 400, `store_not_configured` 409, `not_found` |

```
StoreListing = { id: uuid (StoreProduct id), productId: uuid, sku, name, image: string|null, retailPrice: number|null,
  currency (the store country's currency, e.g. INR), active: boolean, stock: int (= unitsReceived − unitsSold, ≥ 0),
  unitsReceived: int, unitsSold: int, lastDeliveredAt: string|null }
```
Checkpoint 2 changed the stock: `stock` is the store's own on-hand count, and `unitsReserved` and `variants` were added
(API-A sections 0 and 1).
When Dithari marks an order delivered, its units are added here: the storefront Product is created from the ERPNext
item when it does not exist, and a new listing starts switched off, out of the consumer shop and with no retail
price. `active: true` puts it on sale on the regional storefront (consumer channel on); `active: false` takes it off.
`unitsSold` counts the store's paid retail orders (not unpaid, cancelled or failed).

## 9. Stripe webhook (Stripe → backend)
`POST /api/payments/stripe/webhook`: public, body ≤ 64 KiB (`WEBHOOK_MAX_BODY_BYTES`), authenticated by the
`Stripe-Signature` header (HMAC-SHA256 of `t.body` with `STRIPE_WEBHOOK_SECRET`, 300 s tolerance). Events:
`payment_intent.succeeded` (records the card payment on the intent's invoices, oldest due first, and releases the
`awaiting_payment` orders they pay off; only when Stripe's amount and currency equal the intent's and its
`metadata.dithari_intent_id` matches), `payment_intent.payment_failed`, `payment_intent.canceled`,
`payment_intent.processing`, `payment_intent.requires_action`; others are acknowledged and ignored. Idempotent per
event id and per PaymentIntent. Answers `{ "received": outcome }` with `200` (recorded/updated/duplicate/ignored/…),
`400` (`bad_signature`, `stale`, `missing`, `malformed`), `503` (`disabled`) or `500` (`error`: Stripe retries).

## 10. Admin API (Dithari admin dashboard)
Staff session (`X-Client-Type: dashboard` from a dashboard origin) and `SUPERADMIN`, or the permission named.
Permissions (seeded and given to SUPERADMIN at start-up; grant them to other roles in Roles & Permissions; there is
no legacy-admin fallback on these endpoints): `distributor:view`, `distributor:manage`, `distributor:orders`,
`distributor:payments`, `distributor:catalog`. In the tables, "read" = `distributor:view` or the area's permission.
Errors use the same `data.code` envelope.

### Companies `/api/admin/distributors` (read: view or manage; write: `distributor:manage`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/api/admin/distributors?status=active\|suspended&countryCode=&q=` | | `Company[]` (no `members`; `memberCount`) |
| GET | `/api/admin/distributors/stores?countryCode=` | | `[{ id, name, slug, countryCode, status }]` |
| POST | `/api/admin/distributors` | `CompanyInput` with `owner: { name, email }` | `Company` (201); invites the owner |
| GET | `/api/admin/distributors/{id}` | | `Company` (with `members`) |
| PATCH | `/api/admin/distributors/{id}` | any `CompanyInput` field, `status: "active"\|"suspended"`, `clearStore: true` | `Company` |
| POST | `/api/admin/distributors/{id}/members` | `{ name, email, role }` | `TeamMember` (201) |
| POST | `/api/admin/distributors/{id}/members/{memberId}/resend-invite` | | `TeamMember` |
| PATCH | `/api/admin/distributors/{id}/members/{memberId}` | `{ role?, status?: "active"\|"disabled", approvalLimit?, clearApprovalLimit? }` | `TeamMember` |

```
CompanyInput = { name (≤200), countryCode (alpha-2 or alpha-3), storeId?: uuid, tradeLicenseNumber?, tradeLicenseExpiry?:
  "YYYY-MM-DD", taxId?, contactName (≤160), contactEmail, contactPhone?, address?: { line1, line2, city, region, postalCode,
  country }, creditLimit?: number (default 0 = no buying on account), paymentTermDays?: int (default 30, 0–180),
  erpCustomer?: string (ERPNext Customer name for Sales Orders) }
Company = { id, name, status: "active"|"suspended", countryCode, countryName, store: { id, name, slug }|null,
  tradeLicenseNumber, tradeLicenseExpiry, taxId, contactName, contactEmail, contactPhone, address: OrderAddress, creditLimit,
  paymentTermDays, currency, erpCustomer, createdAt, updatedAt, members: TeamMember[]|null, memberCount, openBalance,
  overdueBalance }
```
With no `storeId`, the company is linked to its country's active store when there is exactly one; otherwise link it
with PATCH. On PATCH a field sent as `null` (or left out) is unchanged; a text field sent as `""` is cleared;
an `address` object replaces every address line (blank lines clear it). `tradeLicenseExpiry` cannot be
cleared (a blank date reads as null), only changed. Errors: `company_exists` 409, `country_not_found` 400, `store_not_found` 400 (unknown, or in another
country), `email_taken` 409, `member_exists` 409, `invalid_input` 400, `last_owner` 409.

### Catalog `/api/admin/distributor-catalog` (read: view or catalog; write: `distributor:catalog`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/items?q=&hidden=&group=&brand=&page=0&size=50` | | `{ content: AdminCatalogItem[], page, size, totalElements, totalPages }` (`size` ≤ 200; `group`/`brand` match `itemGroup`/`brand` exactly, ignoring case) |
| GET | `/facets` | | `{ itemGroups: string[], brands: string[] }` (the values in the mirror, for the filters) |
| PATCH | `/items/{id}` | `{ priceOverride?: number, clearPriceOverride?: boolean, hidden?: boolean, minOrderQty?: int ≥ 1 }` | `AdminCatalogItem` |
| POST | `/sync` | | `SyncRun` (202, runs in the background) |
| GET | `/sync/runs?limit=10` | | `SyncRun[]` |
| GET | `/config` | | `{ erpEnabled, scheduledSync, intervalMinutes, priceList, warehouses: string[], standardRateFallback, currency, lastRun: SyncRun\|null }` |

```
AdminCatalogItem = { id, itemCode, name, itemGroup, brand, image, description, uom, erpDisabled, removedFromErp, erpPrice,
  erpPriceCurrency, standardRate, priceOverride, price, priceSource: "override"|"price_list"|"standard_rate"|"none",
  erpStock, reserved, available, hidden, minOrderQty, syncedAt, buyable }
SyncRun = { id, trigger: "scheduled"|"manual", status: "running"|"succeeded"|"failed", startedAt, finishedAt, itemsSeen,
  itemsCreated, itemsUpdated, itemsRemoved, error }
```
Errors: `erp_disabled` 409 (ERPNEXT_ENABLED off), `sync_running` 409, `invalid_input` 400.

### Packages `/api/admin/distributor-packages` (read: view or catalog; write: `distributor:catalog`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?status=draft\|published\|archived` | | `AdminPackage[]` |
| GET | `/{id}` | | `AdminPackage` |
| POST | `/` | `PackageInput` | `AdminPackage` (201, status draft) |
| PUT | `/{id}` | `PackageInput` | `AdminPackage` |
| POST | `/{id}/status` | `{ status: "draft"\|"published"\|"archived" }` | `AdminPackage` |
| POST | `/{id}/image` | multipart `file` (JPEG, PNG or WebP, ≤ 5 MB) | `AdminPackage` |
| DELETE | `/{id}` | | `null` |

```
PackageInput = { code?: string (2–40, [A-Z0-9_-]; generated "PKG-xxxxxx" when blank on create), name (1–160),
  description? (≤4000), imageUrl?: "https://…", lines: [{ itemCode, quantity (1–10000) }] (1–50, items must be in the
  synced catalog), price: number > 0, availableFrom?, availableUntil? (after from), maxPerDistributor?: int ≥ 1,
  featured?: boolean, warrantyMonths?: 0–120, companyIds?: uuid[], countryCodes?: string[] }   // empty lists = everyone
AdminPackage = { id, code, name, description, image (signed URL or imageUrl), imageUrl, lines: [{ itemCode, quantity, name,
  available, catalogItemId }], price, currency, status, availableFrom, availableUntil, maxPerDistributor, featured,
  warrantyMonths, companyIds, countryCodes, stock, orderedCount, createdAt, updatedAt }
```
`image` is what to show: a signed link (it expires within hours) for an uploaded picture, else `imageUrl`. An
upload clears `imageUrl`; saving an `imageUrl` replaces the upload; saving with no `imageUrl` keeps it. Sending
the signed link of an uploaded package picture as `imageUrl` (what "duplicate" does) keeps that picture by its
storage key, so the copy does not break when the link expires.
Errors: `package_code_taken` 409, `item_not_found` 400 (`itemCode`), `package_invalid` 409 (publishing with no
lines), `package_in_use` 409 (delete: only a never-ordered draft; archive instead), `document_type`/`document_size`
400 (image), `invalid_input` 400.

### Orders `/api/admin/distributor-orders` (read: view or orders; write: `distributor:orders`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?status=&companyId=&q=&page=0&size=50` | | `{ content: AdminOrder[], page, size, totalElements, totalPages }` (`q` matches number, PO, company) |
| GET | `/approvals?companyId=&status=` | | `ApprovalRequest[]` with `company` |
| GET | `/{id}` | | `AdminOrder` |
| POST | `/{id}/processing` | | `AdminOrder` |
| POST | `/{id}/ship` | `{ carrier (1–80), trackingNumber (1–80), parcels: int ≥ 1, weightKg?, eta?: ISO-8601 instant (`2026-12-02T12:00:00Z`; a plain date is refused), mode?: "parcel"\|"freight" }` | `AdminOrder` |
| POST | `/{id}/deliver` | `{ receivedBy?, reference? }` (optional body) | `AdminOrder`; adds the units to the region store |
| POST | `/{id}/cancel` | `{ reason (1–500) }` | `AdminOrder` |
| POST | `/{id}/erp-sync` | | `AdminOrder` (pushes the Sales Order now) |
| POST | `/{id}/stock-push` | | `AdminOrder` (re-pushes a delivered order with no push recorded; otherwise a no-op) |

`AdminOrder` = every `Order` field (flattened) + `{ company: { id, name, countryCode }, stockPushedAt, stockPushError,
erp: { enabled, salesOrder, syncedAt, error } }`. Transitions: `placed → processing → shipped → delivered`; cancel from
`awaiting_payment`, `placed`, `processing`; `awaiting_payment → placed` happens only by payment. Delivery and the store
push are one transaction: if the push fails, the order stays `shipped`. Errors: `invalid_transition` 409 (`from`,
`to`), `awaiting_payment` 409, `final_status` 409, `store_not_configured` 409, `store_listing_conflict` 409,
`reason_required` 400, `reason_too_long` 400, `erp_disabled` 409, `invalid_input` 400 (`field`).

### Payments `/api/admin/distributor-payments` (read: view or payments; write: `distributor:payments`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/bank-transfers?status=&companyId=` | | `AdminBankTransfer[]` |
| GET | `/bank-transfers/{id}` | | `AdminBankTransfer` |
| GET | `/bank-transfers/{id}/proofs/{fileId}/url` | | `{ url, expiresAt }` (10 min) |
| POST | `/bank-transfers/{id}/start-review` | | `AdminBankTransfer` |
| POST | `/bank-transfers/{id}/approve` | `{ amountReceived: number > 0 (2 dp) }` | `AdminBankTransfer` |
| POST | `/bank-transfers/{id}/reject` | `{ reason: "proof_unreadable"\|"amount_mismatch"\|"funds_not_received"\|"wrong_reference"\|"other", note? }` | `AdminBankTransfer` |
| GET | `/invoices?companyId=&status=open\|paid\|void` | | `AdminInvoice[]` |
| GET | `/invoices/{id}` | | `AdminInvoice` |
| GET | `/card-payments?companyId=` | | `CardPayment[]` with `company` |
| GET | `/config` | | `{ stripeEnabled, stripeConfigured, webhookUrl, bankDetails }` (no secrets) |

`AdminBankTransfer` = `BankTransfer` + `company`; `AdminInvoice` = `Invoice` + `company` (both flattened); `company` =
`{ id, name, countryCode }` as on `AdminOrder`.
Approval applies `amountReceived` to the transfer's invoices oldest due date first, capped at each balance (partial
payments allowed); invoices paid in full release their `awaiting_payment` orders; money beyond the balances is
`decision.unapplied`. Approve or reject works from `submitted` or `under_review`. Errors: `not_open` 409,
`invalid_amount` 400, `reason_required` 400 (no or unknown reason, or `other` without a note), `reason_too_long` 400.

## 11. Emails (Dithari branding, sent after the change commits)
Plain text in the Dithari layout (every value escaped), each with a button to the page it concerns on the
distributor dashboard: `/set-password?token=`, `/orders`, `/approvals`, `/invoices`, `/payments`, `/my-store`.
Invite (set-password link); order received (owners + the person who placed it, and `DISTRIBUTOR_NOTIFY_EMAILS`);
payment confirmed / order placed; approval requested (owners + finance) and decided (requester); bank transfer
received (owners + finance, and staff), approved and rejected (owners + finance + submitter); order shipped and
delivered (owners + logistics + the person who placed it); order cancelled.

## Changelog
- Checked against the merged code on 29 Nov 2026 (documentation only): a note at the top names the later
  documents; section 0 points to checkpoint 2's bodies and UUID-only paths; section 6 is marked as superseded in
  part by API-A sections 0 and 5 (real credit notes, `credit_note` statement entries and invoice payments,
  `availableCredit`); section 8 points to API-A's per-store stock; `|` inside table cells is escaped so every
  table renders.
- Draft 2.1 (contract check of both dashboards, 29 Nov; documentation only, no code change): section 0
  gained the unknown-request-field rule, UUID path ids and the empty-address/`AdminOrder` null notes;
  section 10 spells out PATCH null vs `""` for companies.
- Draft 2 (implemented): MFA enroll start fields are `qrDataUri`/`account` (the existing DTO); ship `eta` is an
  ISO instant; admin catalog gained `group`/`brand` filters and `/facets`; package image rules spelled out;
  CORS and third-party cookie notes in section 1; sign-in errors carry no `data.code` (shared sign-in rules); set-password codes are
  `password_invalid`/`password_mismatch`; added `invite_cooldown` 429, `company_exists`, `package_invalid`,
  `store_listing_conflict`, `reason_too_long`, `price_required`; webhook answers `{received}`; quote `problems` are
  `{code, ...details}` maps; admin company input gained `clearStore`, member update `clearApprovalLimit`; catalog config
  gained `standardRateFallback` (the standard_rate fallback now ships off); `/api/distributor/payments/{id}` returns a `CardPayment`.
- Draft 1: first version.
