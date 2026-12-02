# Distributor API contracts

The contracts of the backend API behind the distributor dashboard and the distributor pages of the Dithari admin
dashboard. Everything here is implemented in this repository (package `com.buyology.ecommerce.distributor`, plus
part C's changes elsewhere). Paths, field names, enum values and error codes are what the code does; each file's
Changelog records its changes. Last checked against the merged code on 29 Nov 2026.

| File | Covers | Migrations |
|---|---|---|
| [API.md](API.md) | Checkpoint 1. Conventions (envelope, `data.code` errors, ids, money, times, unknown request fields, UUID path ids, roles, company scope, rate limits), sign-in and 2FA, session, account and team, catalog and packages, warehouses, checkout, orders and approvals, invoices and statements, card and bank-transfer payments, My store, the Stripe webhook, the admin API, emails. | V80–V83 |
| [API-A.md](API-A.md) | Checkpoint 2, part A: commerce. What changed for checkpoint 1's endpoints, per-store stock, store orders, allocations, quotes, returns and credit notes, saved carts, policies, the company profile, in-app notifications and email preferences (every event, part B's included), admin packages, the Stripe status poll, and the adapters part B uses. | V84–V89 |
| [API-B.md](API-B.md) | Checkpoint 2, part B: programme and network. Resellers, leads, sell-out reports, targets and rebates, marketing funds (MDF), the agreement, compliance documents, support tickets, the programme summary, settings and files. | V90–V95 |
| [API-C.md](API-C.md) | Checkpoint 2, part C: the supplier 2FA reset, the push-token handover on sign-in and sign-out, Dithari texts and data changes, the legal-name and photo-stamp settings. | V96–V97 |

## Reading order

1. [API.md](API.md) section 0: the conventions every other file relies on. Then the rest of API.md.
2. [API-A.md](API-A.md), starting with its section 0 (what changed for checkpoint 1's endpoints). Section 9
   lists every in-app notification, part B's included.
3. [API-B.md](API-B.md). Its payouts and notifications go through part A: API-B section 10 and API-A section 12.
4. [API-C.md](API-C.md), on its own: it changes endpoints outside the distributor area.

Code comments in both dashboards, and a few in this repository, cite these files by name and section ("API-A.md §4",
"API-B section 5"), so keep the file names and the section numbers. A contract change goes into the file concerned
and its Changelog.
