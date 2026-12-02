# Distributor commerce API (checkpoint 2, part A)

Status: **implemented**, checked against the merged code on 29 Nov 2026. Implemented in this repository: package
`com.buyology.ecommerce.distributor` (the per-store stock of section 1 also changes the storefront's order and
product code), migrations V84–V89. Paths, field names, enum values and error codes below are what the code does.
This part builds on the checkpoint 1 contract, [API.md](API.md): everything in its section 0 (envelope, `data.code`
errors, ids, money, times, UUID path ids, unknown-field rule, rate limits, company scope) applies here too, and
section 0 below adds this part's bodies and paths. This file lists only what is new or changed. Part B (programme
and network, [API-B.md](API-B.md)) pays out through this part's credit notes and notifies through its in-app feed
(section 12). Changes go in the Changelog at the end.

## 0. What changed for existing endpoints

- `CheckoutInput.lines[]` gains `allocationId?: "AL-…" | uuid` (see section 3). Unknown fields are still
  ignored in checkout bodies.
- `OrderLine` gains `allocationId?: "AL-…"` and `quoteId?: "Q-…"`; a line drawn from an allocation has
  `key: "allocation:AL-…"` (the dashboard's `allocationLineKey`).
- `Order` gains `quoteId?: "Q-…"` and `autoCancelAt?: ISO instant` (an unpaid bank-transfer order: when it
  is cancelled automatically, see section 7).
- `StoreListing` (`/api/distributor/store/products`): `stock` is now the store's own on-hand count (section
  1). New fields: `unitsReserved: int`, `variants: StoreVariantStock[]`.
- `GET /api/distributor/credit-notes` returns real credit notes (section 5); invoice payments may have
  `method: "credit_note"` with `reference: "CN-…"`.
- `Statement` entries may have `type: "credit_note"`; `Statement` gains `availableCredit: number`.
- `Account` gains `deliveryNotes: string | null`.
- `GET /api/distributor/session` → `permissions` may contain the backend additions `storeOrders.view`,
  `storeOrders.fulfil` and `bankTransfers.submit` (section 7).
- `POST /api/admin/distributor-packages` and `PUT /api/admin/distributor-packages/{id}` accept
  `status?: "draft"|"published"|"archived"` (section 10).
- **Request bodies.** Checkpoint 1's unknown-field rule holds: a field a body does not list is refused with
  `400 "Malformed or unreadable request body"` (no code). The new bodies that ignore unknown fields are
  `NewQuoteInput` and its items, `AcceptQuoteInput` (and its `shipTo`), and the return `photos` references
  (`{ id }` objects, so a whole `StoredFile` can be sent back). Every other body of this part is strict: the
  store-order status body, the allocation release body, the quote message, counter and decline bodies,
  `NewRmaInput`, the credit-note apply body, the saved-cart body and its lines, `ProfileInput` and its
  `billingAddress`, the notification-preferences body and its channel objects, and the admin bodies.
- **Path ids.** Besides checkpoint 1's, these path variables are UUID-only (anything else answers
  `400 "Invalid value … for parameter …"`, no code): store orders `{id}`, saved carts `{id}`, notifications
  `{id}` and return photos `{fileId}`. Allocations (`AL-…`), quotes (`Q-…`), returns (`RMA-…`) and credit
  notes (`CN-…`) accept the number or the UUID.

New role actions (enforced by the backend, and listed in the dashboard's `permissions.ts`):

| Action | Roles |
|---|---|
| `storeOrders.view` | owner, buyer, finance, logistics |
| `storeOrders.fulfil` | owner, logistics |

Existing actions used here: `allocations.view` (owner, buyer, logistics), `checkout` (owner, buyer),
`quotes.manage` (owner, buyer), `returns.manage` (owner, buyer, logistics), `savedCarts.manage` (owner,
buyer), `notifications.view` (all), `application.edit` (owner), `invoices.view` (owner, buyer, finance),
`invoices.pay` (owner, finance), `orders.view` (all), `store.view` (all).

## 1. Per-store stock (how the region store's units work now)

No new distributor endpoints; this is behaviour plus the `StoreListing` fields.

- A listing (StoreProduct) of a distributor's region store keeps **its own on-hand count**
  (`store_products.stock_on_hand`; a variant keeps its own `store_product_variants.stock`). Dithari's own
  listings (the UAE store today) have no own count and behave exactly as before: product-wide counts,
  ERPNext refreshes, nothing changed.
- **Delivery** of a distributor order adds its units to the listing's own count (an ERPNext item code that
  is a product variant's SKU goes to that variant's row in the store). It no longer touches the
  product-wide count, which is Dithari's.
- **Retail checkout** on the regional storefront takes the units from the store's own count when the order
  is created (a reservation: an unpaid order holds them), refuses when they are not there ("Only N left in
  stock." / "This item is now out of stock."), and never touches the product-wide count for those lines.
  Add-to-cart and quantity changes are capped by the same count; Dithari's product-wide "out of stock" flag
  does not block a listing that has its own units.
- **Cancellations, failed payments and superseded checkouts** give the units back to the store's count.
  **Returns** (a refund request Dithari marks "received") give them back too, once per order.
- **ERPNext** imports and syncs never write the store's own count. Retail sales from a distributor's own
  units are not pushed to Dithari's ERPNext (setting `DISTRIBUTOR_STORE_SALES_TO_ERP`, default false).
- The storefront product API (product cards and pages) shows a distributor-stocked listing's availability
  from the store's own count (`availabilityStatus`, `availableQuantity`, `stockQuantity`) when that store
  is the product's primary store for the visitor's country.

```
StoreListing = { id: uuid (StoreProduct id), productId: uuid, sku, name, image: string|null,
  retailPrice: number|null, currency (store country's), active: boolean,
  stock: int,            // on hand now: the store's own count (+ its variants), never below 0
  unitsReceived: int,    // delivered by Dithari, all time
  unitsSold: int,        // in paid or cash orders that were not cancelled, failed or returned
  unitsReserved: int,    // held by retail orders still waiting for an online payment
  lastDeliveredAt: string|null,
  variants: StoreVariantStock[] }   // [] for products without variants
StoreVariantStock = { id: uuid (store variant row), variantId: uuid, sku: string, stock: int, active: boolean }
```

Dithari admin (store products): `StoreProductResponse` gains `stockOnHand: number|null` (null = the
listing uses the product-wide count, i.e. every Dithari listing).

## 2. Store orders (retail orders of the distributor's store)

Retail orders placed on the regional storefront that contain lines of the company's region store. Online
orders still waiting for their payment are not listed; cash-on-delivery orders are listed from the start
(they are packed before they are paid). Refunds and cancellations stay with Dithari staff.

| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| GET | `/api/distributor/store/orders?status=&q=&page=0&size=50` | `storeOrders.view` | | `{ content: StoreOrder[], page, size, totalElements, totalPages }` (newest first, `size` ≤ 100) | `store_not_configured` 409, `invalid_input` (`field`: status) |
| GET | `/api/distributor/store/orders/{id}` (order UUID) | `storeOrders.view` | | `StoreOrder` | `not_found` |
| POST | `/api/distributor/store/orders/{id}/status` | `storeOrders.fulfil` | `{ status, carrier?, trackingNumber?, note? }` | `StoreOrder` | below |

`status` filter: one `RetailStatus`, or `open` (to fulfil: cash pending_payment, paid, packaging,
ready_for_pickup, in_courier, in_transit) or `done` (delivered, cancelled, failed). `q` matches the order
number (`#1A2B3C4D` or its 8 characters), the customer name or phone.

```
RetailStatus = "pending_payment"|"paid"|"packaging"|"ready_for_pickup"|"in_courier"|"in_transit"
             |"delivered"|"cancelled"|"failed"
StoreOrder = { id: uuid, number: "#1A2B3C4D" (what the customer's emails show), createdAt, status: RetailStatus,
  paymentMethod: "online"|"cash_on_delivery", paid: boolean, amountToCollect: number|null (cash orders not yet collected),
  deliveryMethod: "regular"|"express"|"pickup"|"international",
  customer: { name, phone },                       // nothing else about the customer
  deliveryAddress: { line1, line2?, city, region?, postalCode?, country? } | null,   // null for pickup
  pickup: { storeName, storeAddress } | null,
  items: [{ productId, sku, variantSku?, name, image: string|null, quantity, unitPrice, lineTotal }],  // this store's lines
  otherSellerItems: int,                            // lines of other stores in the same order (then view only)
  total: number, currency,
  carrier: string|null, trackingNumber: string|null,
  statusHistory: [{ status: RetailStatus, at, note? }],
  allowedNext: RetailStatus[],                      // what the caller may move it to now ([] for view-only)
  fulfilledByYou: boolean,                          // false when other stores' lines are in the order
  deliveredAt: string|null, cancelledAt: string|null }
// deliveryAddress, items[] and statusHistory[] leave out fields that are null.
```

Status changes: the storefront's own fulfilment rules (`packaging` → `in_courier` → `in_transit` →
`delivered` for delivery, `packaging` → `ready_for_pickup` → `delivered` for pickup; a cash order may go
to `packaging` while unpaid). `carrier` (1–80) and `trackingNumber` (1–80) are required when moving a
delivery order to `in_courier`, optional later; `note` ≤ 500. Each change sends the customer the
storefront's existing status email and push notification, and records who moved it (`DISTRIBUTOR` actor).
Errors: `invalid_transition` 409 (`from`, `to`), `status_not_allowed` 400 (cancelled, failed, paid or an
unknown status), `mixed_order` 409 (other stores' lines: Dithari moves it), `carrier_required` 400,
`store_not_configured` 409, `invalid_input` 400 (`field`), `not_found`.

New retail orders in the store notify the team (`store_order_received`, section 9).

## 3. Allocations

Units Dithari reserves for one distributor at an agreed price until a date. The reserved units leave the
catalog's general stock for everyone (catalog `stock`, admin `reserved`), and the distributor orders them
through checkout lines with `allocationId`.

### Distributor
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| GET | `/api/distributor/allocations` | `allocations.view` | | `Allocation[]` (expiring first, then active, expired, fully ordered, released; then by `reservedUntil`) | |
| GET | `/api/distributor/allocations/{id}` | `allocations.view` | | `Allocation` | `not_found` |
| POST | `/api/distributor/allocations/{id}/release` | `allocations.view` | `{ units: int, note?: string (≤300) }` | `Allocation` | `allocation_unavailable` 409, `allocation_units` 400, `allocation_exceeded` 409 |

Ordering: a checkout line `{ kind: "product", itemId: <catalog product uuid>, quantity, allocationId }`
is priced at the allocation's `unitPrice` (MOQ waived), capped at its remaining units (duplicate lines are
added together) and taken from the reserved units instead of the general stock. Errors (409, with
`allocationId`): `allocation_unavailable` (unknown, another company's, expired, used up, or `itemId` is not
the allocation's item), `allocation_exceeded` (`remaining`). Allocation lines work in quotes
(`/checkout/quote` lists them as problems), orders and approval requests. Cancelling an order gives its
units back to the allocation while it is still active (`order_cancelled` event).

```
Allocation = { id: "AL-…", uuid, createdAt, productId: uuid (catalog product), sku, name, image: string|null,
  brand: string|null, category: string|null, grade: null,
  allocatedUnits, orderedUnits, releasedUnits, remainingUnits,
  unitPrice (agreed, ex VAT), listUnitPrice (catalog price when allocated), currency: "USD",
  reservedUntil: "YYYY-MM-DD" (the last day, Dubai), daysLeft: int (negative once expired),
  status: "active"|"expiring"|"expired"|"fully_ordered"|"released",   // expiring = active, ends within 7 days
  history: [{ type: "allocated"|"ordered"|"released"|"extended"|"expired"|"order_cancelled", at, units,
              orderId?: "DO-…", by: string (member name or "Dithari"), note? }],
  note: string|null }   // Dithari's note
```

### Admin `/api/admin/distributor-allocations` (read: `distributor:view` or `distributor:orders`; write: `distributor:orders`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?companyId=&status=active\|expired\|all&q=` | | `AdminAllocation[]` (`status` default all; `q` matches number, SKU, name) |
| GET | `/{id}` | | `AdminAllocation` |
| POST | `/` | `{ companyId: uuid, catalogItemId?: uuid, itemCode?: string (one of the two), units: int (1–100000), unitPrice: number (> 0, 2 dp), reservedUntil: "YYYY-MM-DD" (today … +365 days), note?: string (≤500) }` | `AdminAllocation` (201) |
| POST | `/{id}/extend` | `{ reservedUntil: "YYYY-MM-DD" (later than the allocation's current `reservedUntil`, ≤ today + 365 days) }` | `AdminAllocation` |
| POST | `/{id}/expire` | `{ note?: string }` (optional body) | `AdminAllocation` (ends it now; the remaining units return to the general stock) |

`AdminAllocation` = `Allocation` + `company: { id, name, countryCode }` (flattened like `AdminOrder`).
Errors: `item_not_found` 400, `insufficient_stock` 409 (`sku`, `requested`, `available`: units free in the
general stock), `company_suspended` 409, `allocation_unavailable` 409 (expire an allocation that has ended;
extend one that has ended or is past its `reservedUntil` day), `invalid_input` 400 (`field`), `not_found`.
A scheduled job (hourly) ends allocations after their `reservedUntil` day (`expired` event). Creating one
notifies the company (`allocation_created`).

## 4. Quotes (RFQ)

### Distributor
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| GET | `/api/distributor/quotes?status=` | `orders.view` | | `Quote[]` (newest first) | |
| GET | `/api/distributor/quotes/{id}` | `orders.view` | | `Quote` | `not_found` |
| POST | `/api/distributor/quotes` | `quotes.manage` | `NewQuoteInput` | `Quote` (201, `requested`) | `no_items` 400, `item_unavailable` 409 (`itemId`), `invalid_input` 400 |
| POST | `/api/distributor/quotes/{id}/messages` | `quotes.manage` | `{ body: string (1–2000) }` | `Quote` | `quote_closed` 409 |
| POST | `/api/distributor/quotes/{id}/counter` | `quotes.manage` | `{ prices: { [itemId]: number }, body?: string }` | `Quote` (`countered`) | `not_offered` 409, `quote_expired` 409, `invalid_input` |
| POST | `/api/distributor/quotes/{id}/accept` | `quotes.manage` | `AcceptQuoteInput` | `{ quote: Quote, order: Order }` (201) | `not_offered` 409, `quote_expired` 409, checkout errors |
| POST | `/api/distributor/quotes/{id}/decline` | `quotes.manage` | `{ reason?: string (≤500) }` | `Quote` (`declined`) | `not_open` 409 |

```
NewQuoteInput = { items: [{ kind: "product"|"package", itemId: uuid, quantity: int (1–100000),
                            targetUnitPrice?: number }] (1–50, one per item),
                  neededBy?: "YYYY-MM-DD", notes?: string (≤1000) }
AcceptQuoteInput = CheckoutInput without `lines`: { deliveryOption, purchaseOrder, incoterm, shipTo?,
                   requestedDeliveryDate?, allowPartialShipments?, paymentMethod, notes? }
Quote = { id: "Q-…", uuid, createdAt, createdBy: string (name), status: QuoteStatus, currency: "USD",
  items: [{ kind, itemId, sku, name, image: string|null, quantity,
            yourUnitPrice (catalog price when requested), targetUnitPrice?, offeredUnitPrice?, counterUnitPrice? }],
  neededBy?, notes?, validUntil?: "YYYY-MM-DD", terms?: string,
  messages: [{ id, at, from: "reseller"|"dithari", authorName, kind: "request"|"offer"|"counter"|"message"|"status",
               body?, status?: QuoteStatus }],   // "reseller" = the distributor's side (the dashboard's type)
  orderId?: "DO-…", declineReason? }
QuoteStatus = "requested"|"offered"|"countered"|"accepted"|"converted"|"declined"|"expired"
```

An offer past its `validUntil` day reads as `expired`. **Accept places the order at once** at the offered
unit prices (stock checked now, MOQ waived, package limits kept), so the quote goes straight to
`converted` with `orderId` (an `accepted` status message is recorded). A buyer whose total is above their
approval limit gets `409 approval_required`; an owner can accept it instead. The order's lines carry
`quoteId`, the order `quoteId`.

Open and closed: `requested`, `offered`, `countered` and `expired` are open; `converted` and `declined` are
closed (messages answer `quote_closed` 409, declines `not_open` 409). An `expired` offer cannot be accepted or
countered (`quote_expired` 409: the distributor asks Dithari to renew it), but either side can still write on
it or decline it, and Dithari can renew it with a new offer (below).

### Admin `/api/admin/distributor-quotes` (read: `distributor:view` or `distributor:orders`; write: `distributor:orders`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?companyId=&status=` | | `AdminQuote[]` |
| GET | `/{id}` | | `AdminQuote` |
| POST | `/{id}/offer` | `{ prices: { [itemId]: number > 0, 2 dp } (every item), validUntil: "YYYY-MM-DD" (today … +90 days), terms?: string (≤1000), body?: string (≤2000) }` | `AdminQuote` (`offered`) |
| POST | `/{id}/decline` | `{ reason: string (1–500) }` | `AdminQuote` (`declined`) |
| POST | `/{id}/messages` | `{ body: string (1–2000) }` | `AdminQuote` |

`AdminQuote` = `Quote` + `company: { id, name, countryCode }`. Offer from `requested`, `countered` or an
expired offer (stored `offered`, past its `validUntil`): a renewal replaces the prices, `validUntil` and `terms`
(`nothing_to_answer` 409 otherwise, e.g. on an offer that is still valid). Decline while open (`not_open` 409);
messages while open (`quote_closed` 409). Errors also `invalid_input` (`field`: prices, validUntil, terms, body,
reason), `reason_required` 400.

## 5. Returns (RMA) and credit notes

### Distributor
| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| POST | `/api/distributor/returns/photos` | `returns.manage` | multipart part `file` (PDF/PNG/JPEG by magic bytes, ≤ 10 MB) | `StoredFile` (201) | `document_type` 400, `document_size` 400 |
| GET | `/api/distributor/returns?status=` | `orders.view` | | `Rma[]` (newest first) | |
| GET | `/api/distributor/returns/{id}` | `orders.view` | | `Rma` | `not_found` |
| POST | `/api/distributor/returns` | `returns.manage` | `NewRmaInput` | `Rma` (201, `requested`) | below |
| GET | `/api/distributor/returns/{id}/photos/{fileId}/url` | `orders.view` | | `{ url, expiresAt }` (10 min) | `not_found` |

```
NewRmaInput = { orderId: "DO-…", lineKey: "product:<id>"|"package:<id>"|"allocation:AL-…",
  quantity: int (1 … units of the line not already in an open or settled return; package lines count packages),
  serials: string[] (0–quantity, each 1–64 [A-Za-z0-9-_./]), reason: "dead_on_arrival"|"defective"|"damaged_in_transit"|"wrong_item",
  description: string (1–2000), resolution: "repair"|"replace"|"refund"|"credit_note" (what the distributor asks for),
  photos: [{ id: uuid }] (0–5, uploaded with /returns/photos, not used yet) }
Rma = { id: "RMA-…", uuid, createdAt, createdBy: string, orderId: "DO-…", lineKey, productName, sku, serials, quantity,
  reason, description, photos: StoredFile[], resolution, status: RmaStatus, outcome?: "replaced"|"credited",
  history: [{ status, at, outcome?, note? }], creditNoteId?: "CN-…", creditAmount?: number,
  rejectionReason?: string, unitPrice: number (what one unit of the line cost) }
RmaStatus = "requested"|"approved"|"received"|"resolved"|"rejected"
```
Rules: the order must be `delivered`; arrival problems (`dead_on_arrival`, `damaged_in_transit`,
`wrong_item`) within 14 days of delivery (`DISTRIBUTOR_RETURN_WINDOW_DAYS`), `defective` within 365 days
(`DISTRIBUTOR_RETURN_DEFECT_DAYS`). Errors: `return_not_delivered` 409, `return_window_closed` 409,
`return_warranty_inactive` 409, `return_already_returned` 409 (quantity or a serial already in an open or
settled return), `return_no_units` 400, `return_photo_invalid` 400, `invalid_input` 400 (`field`),
`not_found` (order or line).

### Admin `/api/admin/distributor-returns` (read: `distributor:view` or `distributor:orders`; approve/reject/receive: `distributor:orders`; settle: `distributor:payments`)
| Method | Path | Body | `data` |
|---|---|---|---|
| GET | `/?companyId=&status=` | | `AdminRma[]` |
| GET | `/{id}` | | `AdminRma` |
| GET | `/{id}/photos/{fileId}/url` | | `{ url, expiresAt }` |
| POST | `/{id}/approve` | `{ note?: string (≤500) }` (optional body) | `AdminRma` (`approved`) |
| POST | `/{id}/reject` | `{ reason: string (1–500) }` | `AdminRma` (`rejected`) |
| POST | `/{id}/receive` | `{ note?: string (≤500) }` (optional body) | `AdminRma` (`received`) |
| POST | `/{id}/settle` | `{ outcome: "credited"\|"replaced" (default credited), amount?: number (credited: > 0, ≤ unitPrice × quantity; default that), apply?: "open_invoices"\|"keep_as_credit" (default open_invoices), note?: string (≤500) }` | `AdminRma` (`resolved`) |

`AdminRma` = `Rma` + `company`. Transitions: requested → approved | rejected; approved → received |
rejected; received → resolved. `credited` issues a credit note (reason `return`) and, with
`open_invoices`, applies it at once to the company's open invoices (the return's own order first, then
oldest due); `replaced` closes it without money. Errors: `invalid_transition` 409 (`from`, `to`),
`reason_required` 400, `reason_too_long` 400 (a rejection reason over 500 characters), `invalid_amount` 400,
`invalid_input` 400 (`field`; a note over 500 characters is `field: note`).

### Credit notes
| Method | Path | Action / guard | Body | `data` |
|---|---|---|---|---|
| GET | `/api/distributor/credit-notes` | `invoices.view` | | `CreditNote[]` (newest first) |
| GET | `/api/distributor/credit-notes/{id}` | `invoices.view` | | `CreditNote` |
| POST | `/api/distributor/credit-notes/{id}/apply` | `invoices.pay` | `{ invoiceIds?: ["INV-…"] }` (omit = every open invoice, oldest due first) | `CreditNote` |
| GET | `/api/admin/distributor-payments/credit-notes?companyId=` | view or payments | | `AdminCreditNote[]` |
| GET | `/api/admin/distributor-payments/credit-notes/{id}` | view or payments | | `AdminCreditNote` |
| POST | `/api/admin/distributor-payments/credit-notes/{id}/apply` | `distributor:payments` | same | `AdminCreditNote` |

```
CreditNote = { id: "CN-…", uuid, issuedAt, amount, currency,
  source: "return"|"overpayment"|"rebate"|"mdf",   // rebate/mdf: part B's payouts (section 12)
  sourceRef: string (the record it pays: "RMA-…", "BT-…", "pi_…", "2026-Q3" (a rebate's quarter), "MDF-…"),
  orderId?: "DO-…", rmaId?: "RMA-…", transferId?: "BT-…", paymentIntentId?: "pi_…",
  appliedToInvoiceId?: "INV-…" (the first invoice it paid), applications: [{ invoiceId: "INV-…", amount, at }],
  applied: number, remaining: number, status: "open"|"used", note?: string }
AdminCreditNote = CreditNote + company: { id, name, countryCode }
```
Applying records an invoice payment `{ method: "credit_note", reference: "CN-…" }`, capped at each balance;
an invoice paid in full releases its `awaiting_payment` order like any payment. Only invoices in the note's
currency are paid. Errors: `credit_note_used` 409, `invoice_not_payable` 409 (`invoiceId`; also when no open
invoice is left to pay), `not_found`. In the statement a credit note is one entry when issued
(`type: "credit_note"`, `reference: "CN-…"`, `relatedTo`: its `sourceRef`, `method`: its `source`, `credit` = amount);
its applications are not listed again as payments. `Statement.availableCredit` = what is left on all notes.
A rebate's reference is stored as `<companyId>/2026-Q3`, because references are unique across companies; the
credit-note list, the detail and the statement show only the quarter (`2026-Q3`).

## 6. Saved carts (per member: each member sees only their own)

| Method | Path | Action | Body | `data` | Errors |
|---|---|---|---|---|---|
| GET | `/api/distributor/saved-carts` | `savedCarts.manage` | | `SavedCart[]` (last updated first) | |
| POST | `/api/distributor/saved-carts` | `savedCarts.manage` | `{ name: string (1–80), lines: [{ kind, itemId, quantity }] (1–100) }` | `SavedCart` (201) | `name_required` 400, `cart_empty` 400, `saved_carts_limit` 409 (50 per member), `invalid_input` |
| PATCH | `/api/distributor/saved-carts/{id}` | `savedCarts.manage` | `{ name?, lines? }` | `SavedCart` | same |
| DELETE | `/api/distributor/saved-carts/{id}` | `savedCarts.manage` | | `null` | `not_found` |
| POST | `/api/distributor/saved-carts/{id}/load` | `savedCarts.manage` | none | `SavedCartLoad` | `not_found` |

```
SavedCart = { id: uuid, name, createdAt, updatedAt, createdBy: string, lines: [{ kind, itemId, sku, name, quantity }] }
SavedCartLoad = { savedCart: SavedCart,
  items: CartItemInput & { quantity }[]   // what to put in the cart: { kind, itemId, sku, name, image, moq, maxQuantity (stock now),
                                          //   priceTiers: [{ minQty, unitPrice }], brand?, category?, unitsPerItem, quantity }
  unavailable: [{ kind, itemId, sku, name, quantity, reason: "item_unavailable"|"package_unavailable"|"out_of_stock" }] }
```
Load re-reads the catalog: prices and stock are today's, and nothing is held (the cart is still the
dashboard's; checkout re-prices everything).

## 7. Policies (settings with defaults)

| Method | Path | Action | `data` |
|---|---|---|---|
| GET | `/api/distributor/policies` | any role | `Policies` |

```
Policies = { unpaidCancelDays: int (0 = never), unpaidReminderDaysBefore: int, overpaymentToCredit: boolean,
  buyerCanSubmitProof: boolean, bankTransferDueDays: int, cardOrderExpiryHours: int,
  returnWindowDays: int, defectReturnDays: int }
// unpaidReminderDaysBefore = min(DISTRIBUTOR_UNPAID_REMINDER_DAYS_BEFORE (default 3), unpaidCancelDays − 1),
//   and 0 when unpaidCancelDays is 0: the days before the cancellation that the reminder goes out (0 = none)
```
- **Unpaid bank-transfer orders** (`awaiting_payment`, nothing paid, no transfer waiting for review) are
  cancelled automatically `DISTRIBUTOR_UNPAID_CANCEL_DAYS` days after they were placed (default 14; 0 =
  never), with one reminder email and notification (`order_payment_reminder`) `unpaidReminderDaysBefore` days
  before (3 by default; none when that is 0). `Order.autoCancelAt` says when. The cancellation is the normal one
  (invoice void, stock and allocation units back, email).
- **Over-payments** on an approved bank transfer (`decision.unapplied` > 0) and on a Stripe payment become a
  credit note (reason `overpayment`) instead of only being logged (`DISTRIBUTOR_OVERPAYMENT_TO_CREDIT`,
  default true). The transfer's `decision` gains `creditNoteId?: "CN-…"`.
- **Buyers and bank-transfer proofs**: with `DISTRIBUTOR_BUYER_CAN_SUBMIT_PROOF=true` (default false), buyers
  may upload proofs (`POST /files`), submit transfers, withdraw their own, and read transfers and their
  proofs; their session `permissions` then include `bankTransfers.submit` (owners and finance always have it).

## 8. Company profile

| Method | Path | Action | Body | `data` |
|---|---|---|---|---|
| PATCH | `/api/distributor/account/profile` | `application.edit` (owner) | `ProfileInput` | `Account` |

```
ProfileInput = { contactName?: string (1–160), contactEmail?: string (valid, ≤255), contactPhone?: string (^\+?[0-9 ()-]{7,20}$ or ""),
  billingAddress?: { line1, line2, city, region, postalCode, country } (replaces every line; "" clears one),
  deliveryNotes?: string (≤500, "" clears) }
```
A field left out or `null` is unchanged. The legal name, tax ID, trade licence, country, store and credit
terms stay admin-only: a body with any other field is refused (`400 "Malformed or unreadable request body"`,
the unknown-field rule). The billing address is copied onto orders placed after the change. Dithari staff
(`DISTRIBUTOR_NOTIFY_EMAILS`) get an email naming the fields changed. Errors: `invalid_input` 400 (`field`).

## 9. In-app notifications and email preferences

| Method | Path | Action | Body | `data` |
|---|---|---|---|---|
| GET | `/api/distributor/notifications?unread=true&limit=50&before=<ISO>` | `notifications.view` | | `{ items: AppNotification[], unreadCount: int }` (newest first, `limit` ≤ 100) |
| GET | `/api/distributor/notifications/unread-count` | `notifications.view` | | `{ unreadCount: int }` |
| POST | `/api/distributor/notifications/{id}/read` | `notifications.view` | | `AppNotification` |
| POST | `/api/distributor/notifications/read-all` | `notifications.view` | | `{ unreadCount: 0, updated: int }` |
| GET | `/api/distributor/notification-preferences` | `notifications.view` | | `NotificationPrefs` |
| PUT | `/api/distributor/notification-preferences` | `notifications.view` | `{ events: { [event]: { email: boolean } } }` | `NotificationPrefs` |

```
AppNotification = { id: uuid, event: NotificationEvent, params: { [key]: string|number }, href: string (dashboard path),
                    createdAt, readAt: string|null }
NotificationPrefs = { email: { address: string (the member's sign-in email, read-only) },
                      whatsapp: { number: "", optIn: false },            // not offered: always off
                      events: { [event]: { email: boolean, whatsapp: false } } }   // every event below, default email on
```
Each member has their own feed (notifications are per member, kept 180 days). In-app is always on; the
preference turns that member's email for the event off, for part A's events and part B's alike (part B's
team emails check it too, section 12). Emails to Dithari staff and the reseller invite are not
preference-controlled. Unknown events → `invalid_input` (`field`: events); `whatsapp: true` is ignored.

The preferences list the 36 events of `DistributorNotifier.EVENTS`: the 17 commerce events and the 14
programme events below, which the backend sends, and 5 that nothing sends (listed only, so a saved choice is
kept): `invoice_issued`, `invoice_due_soon`, `invoice_overdue`, `back_in_stock`, `card_payment_succeeded`.

Params are strings or numbers (a null value is left out, a text is cut at 200 characters). Money params are
numbers with `currency` beside them, except the programme's `amount`, which is already formatted
(`"USD 1,234.00"`). Each event goes to the feed of the people listed, and its email to the same people, except
the members who turned that event's email off.

Commerce events (this part):

| event | params | href | recipients |
|---|---|---|---|
| `order_placed` | orderId, total, currency, status | `/orders/{orderId}` | owners + who placed it |
| `order_paid` | orderId | `/orders/{orderId}` | owners + who placed it |
| `order_shipped` | orderId, carrier, trackingNumber | `/orders/{orderId}` | owners + logistics + who placed it |
| `order_delivered` | orderId | `/my-store` | owners + logistics + who placed it |
| `order_cancelled` | orderId, reason? | `/orders/{orderId}` | owners + who placed it |
| `order_payment_reminder` | orderId, invoiceId, cancelOn (YYYY-MM-DD) | `/orders/{orderId}` | owners + finance + who placed it |
| `approval_requested` | requestId, requester, total, currency | `/approvals/{requestId}` | owners + finance |
| `approval_approved` / `approval_rejected` | requestId, orderId? / reason? | `/approvals/{requestId}` | the requester |
| `bank_transfer_submitted` | transferId, amount, currency | `/payments/bank-transfers/{transferId}` | owners + finance |
| `bank_transfer_approved` | transferId, amount, currency, receiptId | `/payments/bank-transfers/{transferId}` | owners + finance + submitter |
| `bank_transfer_rejected` | transferId, reason (the reason code) | `/payments/bank-transfers/{transferId}` | owners + finance + submitter |
| `allocation_created` | allocationId, name, units, until | `/allocations` | owners + buyers + logistics |
| `quote_updated` | quoteId, status: `offered` (a new or renewed offer), `declined` (Dithari declined the quote) or `message` (Dithari wrote) | `/quotes/{quoteId}` | owners + who requested it |
| `rma_updated` | rmaId, status: `approved`, `rejected`, `received`, or on settling the outcome, `credited` or `replaced` (never `resolved`) | `/returns/{rmaId}` | owners + logistics + who opened it |
| `credit_note_issued` | creditNoteId, amount, currency | `/invoices` | owners + finance |
| `store_order_received` | orderId (uuid), number ("#1A2B3C4D"), units | `/my-store/orders/{orderId}` | owners + logistics |

Programme events (part B, [API-B.md](API-B.md)):

| event | params | href | recipients |
|---|---|---|---|
| `lead_assigned` | company (the lead's business name), hours (to answer: `DISTRIBUTOR_LEAD_RESPONSE_HOURS`) | `/leads/{LD-…}` | owners + buyers |
| `lead_due_soon` | company, hours (left) | `/leads/{LD-…}` | owners + buyers |
| `lead_overdue` | company | `/leads/{LD-…}` | owners + buyers (Dithari staff get an email too) |
| `sell_out_due` | period (a label: "October 2026"), dueDate (YYYY-MM-DD: the due date, or the correction deadline of a report sent back) | `/sell-out/{YYYY-MM}` | owners + buyers + logistics |
| `sell_out_overdue` | period, dueDate | `/sell-out/{YYYY-MM}` | owners + buyers + logistics |
| `sell_out_accepted` | period | `/sell-out/{YYYY-MM}` | owners + buyers + logistics |
| `sell_out_correction` | period, comment | `/sell-out/{YYYY-MM}` | owners + buyers + logistics |
| `rebate_settled` | quarter (int, 1–4), year (int), amount (formatted: "USD 1,234.00"), creditNoteId | `/targets` | owners + finance |
| `mdf_request_decided` | requestId, title, status (`pre_approved` or `declined`) | `/mdf/{requestId}` | owners + buyers + the request's creator |
| `mdf_claim_decided` | requestId, title, status (`claim_approved` or `claim_rejected`), amount (formatted: the claimed amount) | `/mdf/{requestId}` | owners + buyers + the request's creator |
| `document_reviewed` | kind, status (`approved` or `rejected`) | `/documents` | owners |
| `document_expiry` | kind, status (`expiring` or `expired`), days (left, or since it expired) | `/documents` | owners (Dithari staff get an email when it expired) |
| `support_updated` | ticketId, subject, status (`waiting_on_you`: Dithari replied; `resolved`) | `/support/{ticketId}` | owners + the ticket's creator |
| `reseller_joined` | company (the reseller's) | `/resellers/{resellerId}` (uuid) | owners + buyers (in-app only: no email) |

Links: the bank-transfer links are `/payments/bank-transfers/{transferId}`; the dashboard's page for a transfer
is `/payments/{transferId}`, and the distributor dashboard maps the link (its `src/lib/notifications/api.ts`). Programme payouts
are announced by `rebate_settled` and `mdf_claim_decided` only: `credit_note_issued` is for return and
over-payment notes. Backend-only events, not in the dashboard's original `NotificationEvent` list (the dashboard
keeps them as `API_ONLY_EVENTS`): `order_paid`, `order_cancelled`, `order_payment_reminder`,
`credit_note_issued`, `store_order_received`. The invite email has no in-app entry.

## 10. Admin packages

| Method | Path | Body | `data` |
|---|---|---|---|
| POST | `/api/admin/distributor-packages/{id}/duplicate` | `{ code?: string, name?: string }` (optional body) | `AdminPackage` (201) |

A draft copy: lines, price, window, limit, featured, warranty, eligible companies and countries and the
picture (by storage key, so it does not expire) are copied; `code` defaults to a new `PKG-xxxxxx`, `name`
to "<name> (copy)". `POST /` and `PUT /{id}` accept `status`, applied after the save with the same rule as
`POST /{id}/status` (publishing needs a line: `package_invalid` 409). Errors as for create.

## 11. Stripe card payments (finishing with Stripe.js)

- `GET /api/distributor/payments/config` already returns `publishableKey` (`pk_…`) whenever card payments are
  on and the key is set (`STRIPE_PUBLISHABLE_KEY`); `POST /payments/intents` returns it too.
- New: poll after `stripe.confirmPayment` resolves.

| Method | Path | Action | `data` |
|---|---|---|---|
| GET | `/api/distributor/payments/intents/{id}/status` (`pi_…`) | the intent's creator, or `payments.view` | `IntentStatus` |

```
IntentStatus = { id: "pi_…", status: string (Stripe's: requires_payment_method|requires_confirmation|requires_action|processing|succeeded|canceled),
  paymentStatus: "pending"|"processing"|"succeeded"|"failed"|"canceled", recorded: boolean (on the invoices),
  amount, currency, purpose: "order"|"invoices", invoiceIds: ["INV-…"], orderRef?: "DO-…", orderStatus?: OrderStatus,
  failureCode?: string, checkedAt }
```
While the payment is not recorded and not finished, the server re-reads the intent from Stripe (at most
once every 3 s per intent) and, when Stripe reports it succeeded for the intent's exact amount, currency and
metadata, records it exactly as the webhook does (the two are idempotent together). Poll every 2 s until
`recorded` or `paymentStatus` is `failed`/`canceled`, for up to 60 s, then show "processing" and refetch
later. Errors: `forbidden`, `not_found`, `card_payments_disabled` 409.

## 12. Shared with part B (programme)

Part B ([API-B.md](API-B.md)) pays money out through this part's credit-note ledger and notifies the team
through this part's in-app feed. The adapters:

- **Credit notes: `billing/AccountProgrammeCreditNotes`** implements part B's `ProgrammeCreditNotes` on this
  part's ledger (`DistributorCreditNoteService.issue`). It runs inside the settlement's own transaction
  (propagation `MANDATORY`), so the payout and its note commit together or not at all, and it issues one note
  per paid record (idempotent per `source` + `sourceRef`, like every credit note):
  - a settled rebate: `source: "rebate"`, `sourceRef` stored as `<companyId>/<YYYY-Qn>` and shown as `YYYY-Qn`
    in the credit-note list and on the statement (`DistributorCreditNote.displayRef`);
  - an approved MDF claim: `source: "mdf"`, `sourceRef` = the request number (`MDF-…`).

  The notes are left as credit on the account (not applied to an invoice). They appear in
  `GET /api/distributor/credit-notes` and on the statement, count in `Statement.availableCredit`, and can be
  applied to invoices like any other note (section 5). Part B's `payoutOnAccount` and `creditNoteOnAccount`
  read this ledger. No `credit_note_issued` is sent for them: part B's `rebate_settled` and `mdf_claim_decided`
  announce the payout. Part B has no ledger of its own (its V90 migration creates no credit-note table).
- **In-app notifications: `notification/ProgrammeNoticeFeed`.** Part B publishes a Spring event
  `DistributorNotice { companyId, roles, memberIds, event, params, href }` after its change commits
  (`programme/notice/ProgrammeNotices`). This `@EventListener` stores it through
  `DistributorNotifier.deliver(companyId, roles, memberIds, event, params, href)`, in a transaction of its own
  that never throws, so a feed problem cannot undo or fail the change: one entry for each active member holding
  one of `roles`, plus `memberIds`. Part B's events are in the preferences list (`DistributorNotifier.EVENTS`);
  section 9 lists their params and links.
- **Email preferences: `DistributorNotifier.keepingEmail(companyId, event, addresses)`.** Part B's mailer
  (`programme/ProgrammeMailer`) chooses its own recipients, then drops the members of the company who turned
  that event's email off (an address that belongs to no member is kept). Its staff emails and the reseller
  invite are not filtered.

## Changelog
- Checked against the merged code on 29 Nov 2026 (documentation only): section 0 lists the new bodies that
  ignore unknown fields and the UUID-only path ids; section 3: `Allocation` no longer lists `uuid` twice, and
  extending needs a day later than the current `reservedUntil` on an allocation that has not ended; section 4:
  Dithari can renew an expired offer (`POST /{id}/offer` from requested, countered or expired), an expired offer
  stays open for declines and messages, and `counter` also answers `quote_expired`; section 5: `reason_too_long`,
  and the receive and settle notes are capped at 500 like approve's; section 7: `unpaidReminderDaysBefore` is
  computed from the settings, not always 3; section 9 rewritten: the status values of `quote_updated` and
  `rma_updated`, part B's 14 events with their params, the 5 preference-only events, part B's emails follow
  the preferences, the bank-transfer links; section 12 rewritten for the merged adapters
  (`AccountProgrammeCreditNotes`, `ProgrammeNoticeFeed`, `keepingEmail`); `|` inside table cells is escaped so
  every table renders.
- Draft 2 (29 Nov 2026, implemented): credit notes carry `source`/`sourceRef` (was `reason`) to match part B's
  ledger; `store_order_received` params gained `units`; `Allocation` gained `uuid`; section 12 added.
- Draft 1 (29 Nov 2026): first version, written before the code; the implementation follows it.
