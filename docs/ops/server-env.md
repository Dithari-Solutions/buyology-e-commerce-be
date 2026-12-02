# The backend's settings file

Every setting and secret of the production backend (database password, JWT secret, Paymob keys,
switches such as `COD_ENABLED`) is in one file on each web server. GitHub no longer holds them and
no longer sends them: a deploy only tells the server which image to run. This page is the reference
for that file: where it is, how to write it, how to change a value, and how it was first created.

## Where it is

| | |
|---|---|
| Path | `/opt/buyology-ecommerce-be/secrets/backend.env`, on **web-app-1 and on web-app-2** |
| Owner | the deploy user (the account GitHub Actions signs in as, `VPS_USER`) |
| Mode | file `600` (`400` is accepted too), folder `secrets/` `700` |
| Contents | **identical on both servers** |
| Template | `deploy/backend.env.example` in this repository: every key, what it does, its default. No values. |

Check it on a server:

```bash
cd /opt/buyology-ecommerce-be
stat -c '%U %a %n' secrets secrets/backend.env       # deploy user, 700 and 600
sha256sum secrets/backend.env | cut -c1-12           # the fingerprint; the same on both servers
```

How it is used: every `docker compose` call of the deploy reads it with
`--env-file /opt/buyology-ecommerce-be/secrets/backend.env`, and compose puts the values into the
container's environment as `docker-compose.app.yml` says. The container does not see the file
itself. A key that `docker-compose.app.yml` does not name reaches nothing.

Five values come from the deploy itself and never from the file: `IMAGE_TAG`, `WG_BIND_IP`,
`DEPLOY_GID`, `DOCKER_USERNAME` and `PAYMOB_BASE_URL`. A line for one of them in the file is
ignored (the deploy log warns about it).

The deploy also reads one key that compose does not: `FIREBASE_SERVICE_ACCOUNT_KEY`. It decodes it
into `/opt/buyology/firebase/service-account.json`, which the container mounts. When that key is
empty, the JSON file already on the server is kept.

## Format

```
# A comment line.
JWT_SECRET='the value, exactly as it is'
COD_ENABLED='false'
TRUSTED_PROXIES=''
```

- One setting per line: `KEY='value'`. Nothing before the key, no spaces around `=`.
- The value goes in **single quotes**. Inside single quotes compose takes every character as it is:
  a `$`, a backslash, a space or a `#` is part of the value, nothing is expanded.
- A value **cannot contain a single quote** (`'`), and cannot **end in a backslash** (compose would read
  `\'` as an escaped quote). If a password has either, generate a new password.
- A value **cannot span lines**. The two private keys and the Firebase key go on one line:
  - `APPLE_PRIVATE_KEY`: the PEM lines joined by a literal `\n` (a backslash and an n). The app turns
    each `\n` back into a line break. From the `.p8` file:
    `awk 'NR > 1 { printf "%s", "\\n" } { printf "%s", $0 }' AuthKey_XXXXXXXXXX.p8`
  - `COURIER_SERVICE_PRIVATE_KEY`: base64 of the whole PEM file, without line breaks:
    `base64 -w0 courier-private.pem` on Linux, `base64 -i courier-private.pem` on a Mac.
    A literal `\n` does **not** work for this key: the courier code does not convert it.
  - `FIREBASE_SERVICE_ACCOUNT_KEY`: base64 of the service-account JSON, without line breaks:
    `base64 -w0 service-account.json` (Linux) or `base64 -i service-account.json` (Mac).
- Empty is `KEY=''`. An empty or missing key gets the default the template shows (compose's default).
- If a key is written twice, the last line counts (the deploy log warns).
- Lines starting with `#` are comments. Blank lines are fine.

## What the deploy checks first

Before it touches anything, every deploy checks the file and stops with a clear message if:

- the file is missing, is not a regular file, or does not belong to the deploy user;
- the file's mode is not `600` or `400`, or the folder's is not `700`;
- a line is neither `KEY='value'` nor a comment, or a single-quoted value does not close on its line,
  holds a quote or ends in a backslash (it names the line numbers, never the content);
- a **required** key is missing or empty (it names the keys). Required keys are marked in the
  template with a line `# required` above them: the database, Redis and RabbitMQ credentials,
  `JWT_SECRET`, `CORS_ALLOWED_ORIGINS`, the four Contabo storage keys and
  `COURIER_SERVICE_PRIVATE_KEY`;
- `MFA_ENABLED` is `true` without a usable `MFA_SECRET_ENCRYPTION_KEY`, or `MFA_EXEMPT_KEY` is short;
- compose itself cannot read the file.

It **warns** without stopping about keys the template does not list (usually a typo: such a key
reaches nothing), keys written twice, and values not in single quotes.

Then it prints the number of keys and the fingerprint, for example
`Settings file on web-app-1: 202 keys, fingerprint 3f9c0a17be42.` The two servers' lines in the same
run must show the same fingerprint. If they differ, the files differ.

No value is printed, ever. The "Effective feature configuration" block at the end of a deploy shows
the non-secret switches (`COD_ENABLED`, `VAT_RATE_PERCENT`...), as it always has; `(default)` after
one means the file does not set it.

## Change a value

1. **Edit the file on web-app-1**, signed in as the deploy user:

   ```bash
   cd /opt/buyology-ecommerce-be
   nano secrets/backend.env
   ```

2. **Make the same edit on web-app-2.** The files must stay identical.
3. **Compare the fingerprints** on both servers: `sha256sum secrets/backend.env | cut -c1-12`.
4. **Update the copy in the password manager** (see below).
5. **Apply it:** GitHub → this repository → Actions → CI/CD Pipeline → Run workflow, on `main`.
   Editing the file changes nothing in the running containers; they get the new values when the
   deploy recreates them, one server at a time, behind the same checks, health gate and rollback as
   a code deploy. The run deploys whatever `main` holds, so take a database backup first if `main`
   has commits that are not deployed yet (backend deploys go through CI/CD only after a database
   backup).

A manual `docker compose up` on a server also applies the file, but it **skips the health gate and
the rollback**: if the new settings stop the app from starting, that server stays down. Emergencies
only, one server at a time, and with the image tag the server already runs:

```bash
cd /opt/buyology-ecommerce-be
IMAGE=$(docker inspect --format '{{.Config.Image}}' ecommerce-app)   # <user>/ecommerce-app:<tag>
IMAGE_TAG=${IMAGE##*:} DOCKER_USERNAME=${IMAGE%%/*} WG_BIND_IP=10.10.0.2 DEPLOY_GID=$(id -g) \
PAYMOB_BASE_URL=https://uae.paymob.com \
  docker compose --env-file secrets/backend.env -f docker-compose.app.yml up -d
# WG_BIND_IP is 10.10.0.2 on web-app-1 and 10.10.0.3 on web-app-2.
```

A new setting (for developers): it needs a line in `application-prod.properties`, in
`docker-compose.app.yml` and in `deploy/backend.env.example`, with the same default in the last two
(the tests check), and then the line on both servers.

## Keep an encrypted copy

Keep the whole file, exactly as it is on the servers, as a secure note in the company password
manager, and update it after every change. It is the only copy outside the two servers: GitHub no
longer has these values, and a server that is rebuilt gets its file from this copy. Never send the
file by email or chat, and never commit it: the repository holds only the template.

A new or rebuilt web server: create the folder and file as the deploy user, paste the contents from
the password manager, then compare the fingerprint with the other server's:

```bash
install -d -m 700 /opt/buyology-ecommerce-be/secrets
install -m 600 /dev/null /opt/buyology-ecommerce-be/secrets/backend.env
nano /opt/buyology-ecommerce-be/secrets/backend.env
```

## The migration (once)

Until now GitHub Actions sent about 200 secrets and variables over SSH on every deploy. Nobody can
read a GitHub secret back, so a one-off workflow, `.github/workflows/server-env-migrate.yml`
("Server settings file (one-off migration)"), writes the file on both servers from those same
secrets and variables, with the same names and defaults the deploy used. The file then holds exactly
what production runs with today. The workflow writes the file and nothing else: it restarts nothing.

1. **Take a database backup.** Backend deploys go through CI/CD only after a database backup, and
   step 5 is a deploy.
2. **Get the migration workflow onto `main`**, together with `deploy/backend.env.example` (the
   workflow reads the keys and their order from it), but **not yet the new `deploy.yml`**. Put
   `[skip ci]` in the commit message so the push does not start a deploy. A workflow can be run by
   hand only once it is on `main`.
3. **Run it:** Actions → Server settings file (one-off migration) → Run workflow, branch `main`,
   type `write` in the confirm box, leave "overwrite" unticked. It runs on web-app-1, then
   web-app-2. Each prints only `Wrote ... on web-app-N: 202 keys, fingerprint xxxxxxxxxxxx.`
   - If it says the file is already there, nothing was written. Tick "overwrite" only if you mean
     to replace that file with the values in GitHub.
   - If it names keys whose values hold a line break or a single quote, or end in a backslash,
     nothing was written. A line break at the end of a pasted secret is a paste accident: save that
     GitHub secret again without it. A quote or a final backslash has to go at its source (a new
     password). Then run it again. The two keys
     with legitimate line breaks are handled: `APPLE_PRIVATE_KEY` is joined with `\n` and
     `COURIER_SERVICE_PRIVATE_KEY` is written as base64; a wrapped Firebase key loses its line breaks.
4. **Check that both fingerprints match** in that run's log. Then, on each server, check the owner
   and modes (`stat -c '%U %a %n' secrets secrets/backend.env`) and save the file in the password
   manager.

   Optional, and the strongest check: before step 5, record a fingerprint of each value the running
   container has (names and short hashes, no values), on each server:

   ```bash
   docker inspect --format '{{range .Config.Env}}{{println .}}{{end}}' ecommerce-app | sort \
     | while IFS= read -r line; do echo "${line%%=*} $(printf '%s' "$line" | sha256sum | cut -c1-8)"; done \
     > ~/env-before.txt
   ```

5. **Deploy the new `deploy.yml`:** merge the rest of this change to `main` (the new `deploy.yml`,
   `docker-compose.app.yml`, the tests and these docs). The push runs the pipeline. Its log shows
   `Settings file on web-app-N: 202 keys, fingerprint ...`, the same fingerprints as step 4.
6. **Verify:** the deploy is green on both servers; `https://api.buyology.online/actuator/health`
   answers; the "Effective feature configuration" block shows the same values as the last deploy
   before this one; a storefront page, a dashboard sign-in and a product image load. If you
   recorded `~/env-before.txt`, run the same command into `~/env-after.txt` and
   `diff ~/env-before.txt ~/env-after.txt`: no output means the container has exactly the
   environment it had before (only an image-level change, such as a Java version, may show). Then
   delete both files.
7. **Then delete the app secrets and variables from GitHub** (lists below), keeping the ones the
   deploy still uses. From a clone of this repository, with the GitHub CLI signed in as an owner.
8. **Then delete the migration workflow** (`.github/workflows/server-env-migrate.yml`). Its tests
   skip themselves once it is gone. Keep `deploy/backend.env.example`: the deploy needs it.

### If something goes wrong

Until step 7 the old way still works: the old `deploy.yml` reads every value from GitHub, and those
secrets and variables are still there. To go back, restore the previous `deploy.yml` on `main` and
run the pipeline; it deploys exactly as before, ignoring the file. So **do not delete anything in
GitHub before step 6 is done.**

A deploy that stops at the settings checks has touched nothing: the old container keeps serving.
Fix the file on both servers and run the pipeline again.

After step 7 the GitHub values are gone, and the file (with its copy in the password manager) is the
only source. Keep the copy current.

## What stays in GitHub

Secrets (the deploy's own): `VPS_HOST_1`, `VPS_HOST_2`, `VPS_HOST_1_FINGERPRINT`,
`VPS_HOST_2_FINGERPRINT`, `VPS_USER`, `VPS_SSH_KEY`, `DOCKER_USERNAME`, `DOCKER_PASSWORD`.
Variable: `DEPLOY_SKIP_GATES`.

## What to delete from GitHub after step 6

65 secrets and 140 variables. These are every secret and variable the old deploy sent.
`GOOGLE_LOGIN_V2_CLIENT_ID` became `GOOGLE_ALLOWED_AUDIENCES` in the file, and the two Apple sets
(`APPLE_*` and `APPLE_LOGIN_V2_*`, chosen by the variable `APPLE_LOGIN_USE_V2`) became the one set
the deploy was using. A name that turns out to be an organization secret is not deleted by these
commands; check Settings → Secrets and variables → Actions → Organization.

```bash
# Secrets
for name in \
    ANALYTICS_IP_SALT ANTHROPIC_API_KEY APPLE_CLIENT_ID APPLE_IOS_CLIENT_ID APPLE_KEY_ID \
    APPLE_LOGIN_V2_CLIENT_ID APPLE_LOGIN_V2_KEY_ID APPLE_LOGIN_V2_PRIVATE_KEY \
    APPLE_LOGIN_V2_REDIRECT_URI APPLE_LOGIN_V2_TEAM_ID APPLE_PRIVATE_KEY APPLE_REDIRECT_URI \
    APPLE_TEAM_ID BOOTSTRAP_ADMIN_EMAIL BOOTSTRAP_ADMIN_PASSWORD CONTABO_CDN_URL \
    CONTABO_S3_ACCESS_KEY CONTABO_S3_BUCKET_NAME CONTABO_S3_ENDPOINT CONTABO_S3_PUBLIC_URL \
    CONTABO_S3_SECRET_KEY CORS_ALLOWED_ORIGINS COURIER_SERVICE_PRIVATE_KEY DB_PASSWORD \
    DB_USERNAME ERPNEXT_API_KEY ERPNEXT_API_SECRET EXPO_ACCESS_TOKEN \
    FIREBASE_SERVICE_ACCOUNT_KEY GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET GOOGLE_LOGIN_V2_CLIENT_ID \
    GOOGLE_REDIRECT_URI JWT_SECRET MFA_EXEMPT_KEY MFA_SECRET_ENCRYPTION_KEY MONITOR_TOKEN \
    PAYMOB_API_KEY PAYMOB_CARD_IFRAME_ID PAYMOB_CARD_INTEGRATION_ID PAYMOB_HMAC_SECRET \
    PAYMOB_NOTIFICATION_URL PAYMOB_PUBLIC_KEY PAYMOB_REDIRECTION_URL PAYMOB_SECRET_KEY \
    PAYMOB_TABBY_INTEGRATION_ID PAYMOB_TAMARA_INTEGRATION_ID QUIQUP_ACCOUNT_ID QUIQUP_API_KEY \
    QUIQUP_WEBHOOK_SECRET QUIQUP_WEBHOOK_TOKEN RABBITMQ_PASSWORD RABBITMQ_USERNAME \
    RATE_LIMIT_BYPASS_KEY REDIS_PASSWORD SENDGRID_API_KEY SENDGRID_FROM_EMAIL STRIPE_SECRET_KEY \
    STRIPE_WEBHOOK_SECRET TURNSTILE_SECRET TWILIO_ACCOUNT_SID TWILIO_AUTH_TOKEN \
    TWILIO_PHONE_NUMBER TWILIO_VERIFY_SERVICE_SID WEB_BASE_URL; do
  gh secret delete "$name"
done

# Variables
for name in \
    ADMIN_RATE_LIMIT_PER_MINUTE ANALYTICS_ENABLED ANALYTICS_RETENTION_DAYS ANTHROPIC_MODEL \
    APPLE_LOGIN_USE_V2 ASSISTANT_ENABLED ASSISTANT_KNOWLEDGE_PATH \
    ASSISTANT_MAX_CONVERSATIONS_PER_VISITOR_PER_DAY ASSISTANT_MAX_MESSAGES_PER_CONVERSATION \
    ASSISTANT_MAX_MESSAGES_PER_DAY ASSISTANT_MODEL ASSISTANT_TIMEOUT_SECONDS \
    AUTH_REFRESH_RATE_LIMIT_PER_MINUTE AUTH_SIGNUP_REQUIRE_NONCE CATALOG_FIRST_CATEGORY \
    CLIENT_IP_HEADER COD_COUNTRIES COD_ENABLED COD_MAX_ORDER_AED DASHBOARD_ALLOWED_ORIGINS \
    DASHBOARD_SESSION_MAX_HOURS DELIVERY_EXPRESS_ENABLED DELIVERY_EXPRESS_FEE_AED \
    DELIVERY_FLAT_FEE_AED DELIVERY_FREE_SHIPPING_THRESHOLD_AED DELIVERY_QUIQUP_COUNTRIES \
    DELIVERY_QUIQUP_FEE_AED DELIVERY_STANDARD_FEE_AED DISTRIBUTOR_ALLOWED_ORIGINS \
    DISTRIBUTOR_BANK_ACCOUNT_NAME DISTRIBUTOR_BANK_ADDRESS DISTRIBUTOR_BANK_CURRENCY \
    DISTRIBUTOR_BANK_IBAN DISTRIBUTOR_BANK_NAME DISTRIBUTOR_BANK_SWIFT \
    DISTRIBUTOR_BANK_TRANSFER_DUE_DAYS DISTRIBUTOR_BUYER_CAN_SUBMIT_PROOF \
    DISTRIBUTOR_CARD_ORDER_EXPIRY_HOURS DISTRIBUTOR_CATALOG_SYNC_ENABLED \
    DISTRIBUTOR_CATALOG_SYNC_INTERVAL_MS DISTRIBUTOR_CURRENCY DISTRIBUTOR_DASHBOARD_URL \
    DISTRIBUTOR_DELIVERY_EXPRESS_FEE DISTRIBUTOR_DELIVERY_FREIGHT_FEE \
    DISTRIBUTOR_DELIVERY_STANDARD_FEE DISTRIBUTOR_DOCUMENT_EXPIRY_WARNING_DAYS \
    DISTRIBUTOR_ERP_PRICE_LIST DISTRIBUTOR_ERP_SUBMIT_SALES_ORDERS DISTRIBUTOR_ERP_SYNC_ORDERS \
    DISTRIBUTOR_ERP_USE_STANDARD_RATE DISTRIBUTOR_ERP_WAREHOUSES DISTRIBUTOR_INVITE_TTL_HOURS \
    DISTRIBUTOR_LEAD_RESPONSE_HOURS DISTRIBUTOR_MDF_ACCRUAL_PERCENT DISTRIBUTOR_NOTIFY_EMAILS \
    DISTRIBUTOR_OVERPAYMENT_TO_CREDIT DISTRIBUTOR_PROGRAMME_JOBS_ENABLED \
    DISTRIBUTOR_REBATE_TIERS DISTRIBUTOR_RETURN_DEFECT_DAYS DISTRIBUTOR_RETURN_WINDOW_DAYS \
    DISTRIBUTOR_SELL_OUT_DUE_DAY DISTRIBUTOR_SELL_OUT_FIRST_PERIOD \
    DISTRIBUTOR_STORE_SALES_TO_ERP DISTRIBUTOR_SUPPORT_NOTIFY_EMAILS \
    DISTRIBUTOR_SUPPORT_REOPEN_DAYS DISTRIBUTOR_SUPPORT_RESPONSE_HOURS \
    DISTRIBUTOR_UNPAID_CANCEL_DAYS DISTRIBUTOR_UNPAID_REMINDER_DAYS_BEFORE \
    DISTRIBUTOR_VAT_RATE_PERCENT ENFORCE_PRODUCT_STOCK ERPNEXT_AUTO_CREATE_CUSTOMER \
    ERPNEXT_AUTO_CREATE_ITEMS ERPNEXT_BASE_URL ERPNEXT_COMPANY ERPNEXT_CUSTOMER_GROUP \
    ERPNEXT_DEFAULT_ITEM_GROUP ERPNEXT_DEFAULT_UOM ERPNEXT_DEFAULT_WAREHOUSE ERPNEXT_ENABLED \
    ERPNEXT_SHIPPING_ACCOUNT_HEAD ERPNEXT_SUBMIT_DOCUMENTS ERPNEXT_SYNC_ORDERS ERPNEXT_TERRITORY \
    HIBERNATE_DDL_AUTO JWT_ACCESS_TOKEN_MINUTES JWT_REFRESH_MAX_SESSION_DAYS \
    JWT_REFRESH_REUSE_GRACE_SECONDS JWT_REFRESH_TOKEN_DAYS LEGAL_ADDRESS LEGAL_NAME MFA_ENABLED \
    MFA_EXEMPT_EMAILS PARTNERSHIP_RETENTION_DAYS PAYMENTS_CART_FIRST_ENABLED PAYMOB_OWNER_ID \
    PAYMOB_STRICT_PAID_CHECK PROMO_AMOUNT_CURRENCY PUBLIC_RATE_LIMIT_PER_MINUTE \
    QUIQUP_ALLOW_PRODUCTION_WRITES QUIQUP_API_KEY_HEADER QUIQUP_API_KEY_PREFIX QUIQUP_AUTH_MODE \
    QUIQUP_BASE_URL QUIQUP_CANCEL_DEADLINE_MINUTES QUIQUP_CANCEL_ENABLED \
    QUIQUP_CANCEL_MAX_ATTEMPTS QUIQUP_CANCEL_RETRY_INTERVAL_MS \
    QUIQUP_CANCEL_STRICT_CUSTOMER_PREFLIGHT QUIQUP_CONNECT_TIMEOUT_MS QUIQUP_DISPATCH_AUTO_READY \
    QUIQUP_DISPATCH_ENABLED QUIQUP_DISPATCH_KIND QUIQUP_DISPATCH_MAX_ATTEMPTS \
    QUIQUP_DISPATCH_RELEASE_ON_PACKAGING QUIQUP_DISPATCH_RETRY_AFTER_MINUTES \
    QUIQUP_DISPATCH_RETRY_HORIZON_HOURS QUIQUP_DISPATCH_RETRY_INTERVAL_MS QUIQUP_ENABLED \
    QUIQUP_TIMEOUT_MS QUIQUP_WEBHOOK_EVENT_RETENTION_DAYS QUIQUP_WEBHOOK_MAX_AGE_SECONDS \
    QUIQUP_WEBHOOK_REQUIRE_SIGNATURE QUIQUP_WEBHOOK_TOKEN_HEADER RBAC_STRICT_PERMISSIONS \
    REPAIR_AI_ESTIMATE_ENABLED REPAIR_PRICING_PATH SELL_AI_ESTIMATE_ENABLED SELL_PRICING_PATH \
    SPRING_JPA_OPEN_IN_VIEW STRIPE_ENABLED STRIPE_PUBLISHABLE_KEY \
    STRIPE_WEBHOOK_TOLERANCE_SECONDS TRUSTED_PROXIES TRUST_FORWARDED_HEADERS VAT_COUNTRIES \
    VAT_RATE_PERCENT WATERMARK_ENABLED WATERMARK_LOGO WEBHOOK_MAX_BODY_BYTES \
    WEBHOOK_REJECTED_RETENTION_DAYS; do
  gh variable delete "$name"
done
```
