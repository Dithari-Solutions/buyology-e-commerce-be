# Server configuration pack: the conf server and Cloudflare

Ready-to-paste nginx files and the exact steps for the edge in front of this backend and the Dithari
store. Nothing here runs in CI: you apply it on the conf server and in Cloudflare, in the order
below. Each step ends with a check and says how to undo it.

The pack is written to be safe in a public repository: no secrets, and no internal address beyond
the web servers' WireGuard addresses that the deploy files already name.

## The path today

```
visitor ─► Cloudflare, zone dithari.com ─► tunnel "conf-server" ─► nginx on the conf server
              dashboard.dithari.com            ─► 127.0.0.1:8084 ─► web-app-1/2 :3004
              dithari.com and its store names  ─► 127.0.0.1:8086 ─► web-app-1/2 :3005
              api.dithari.com (step 2)         ─► 127.0.0.1:8085 ─► the API's upstream
visitor ─► Cloudflare, zone buyology.online ─► conf server ─► the api.buyology.online nginx site
                                                              (and HAProxy) ─► web-app-1/2 :8080
```

The backends publish port 8080 on their WireGuard addresses only. HAProxy's health checks, the
deploy health gate and Sentinel call them there directly, never through a public name.

The `api.buyology.online` nginx site, its HAProxy frontend and `/etc/nginx/proxy_params.conf` are
in no repository. Step 0 finds them.

## Files

| In this folder | Goes to, on the conf server | Step |
|---|---|---|
| `nginx/conf.d/dithari-api-closed-paths.conf` | `/etc/nginx/conf.d/` | 1 |
| `nginx/sites-available/api.dithari.com` | `/etc/nginx/sites-available/`, linked into `sites-enabled/` | 2 |
| `nginx/sites-available/dithari-store` | `/etc/nginx/sites-available/`, replacing the file of that name | 3 |
| `nginx/snippets/dithari-store-proxy.conf` | `/etc/nginx/snippets/` | 3 |
| `nginx/snippets/dithari-store-geo-off.conf` | `/etc/nginx/snippets/` | 3 |
| `nginx/snippets/dithari-store-geo-on.conf` | `/etc/nginx/snippets/` | 4 |

The `sudo cp docs/ops/...` commands below run from the root of a checkout of this repository on
the conf server; without one, paste each file's contents with `sudo nano <destination>`. After
every nginx change run `sudo nginx -t && sudo systemctl reload nginx`: `-t` refuses a broken file
before anything changes, and a reload keeps open connections.

## Order of steps

0. **Look and back up.** Read-only, then one copy of the configuration.
1. **Close `/actuator` and `/internal` on every API name.** First, so that the new name in step 2
   can never reopen them.
2. **Publish the API as `api.dithari.com`.** The same app under a dithari.com name. A dashboard
   already built with `VITE_API_BASE_URL=https://api.dithari.com` cannot sign in before this step.
3. **One server block per store address:** `dithari.com`, `sa.`, `az.` and `in.dithari.com`.
4. **The store's `X-Geo-Country` header**, one address first. Last, because a region redirect must
   land on an address that already answers (step 3).

Steps 1 and 2 concern the API, steps 3 and 4 the store; within each pair the order matters.

## Step 0: look and back up

On the conf server:

```bash
# Every nginx file, with its listen and server_name lines
sudo nginx -T 2>/dev/null | grep -n -E '^# configuration file|^\s*listen|^\s*server_name'
# The block that serves the API, and the file it is in
sudo nginx -T 2>/dev/null | grep -n -B2 -A2 'server_name[^;]*api\.buyology\.online'
# HAProxy: frontends and what they bind
sudo grep -n -E '^\s*(frontend|backend|bind|use_backend|default_backend)|buyology' /etc/haproxy/haproxy.cfg
# The headers the existing blocks get from their include
sudo cat /etc/nginx/proxy_params.conf
# Who listens where
sudo ss -ltnp | grep -E ':(80|443|808[0-9]) '
```

In Cloudflare, zone `buyology.online`, DNS: if the `api` record is a CNAME to
`<id>.cfargotunnel.com`, the API comes through a tunnel; an A record means Cloudflare connects to
the conf server's public address, and the nginx block listens on 443. Zero Trust → Networks →
Tunnels → `conf-server` lists the names that tunnel publishes and the local address of each.

Back up nginx and HAProxy before the first change:

```bash
sudo tar -C /etc -czf "/root/edge-backup-$(date +%Y%m%d-%H%M).tgz" nginx haproxy
sudo sh -c 'ls -l /root/edge-backup-*'    # inside sh -c, so root expands the name
```

Undo for any step below: `sudo tar -C /etc -xzf /root/edge-backup-<date>.tgz`, then
`sudo nginx -t && sudo systemctl reload nginx` and `sudo systemctl reload haproxy`.

## Step 1: close /actuator and /internal on every API name

The edge must never pass `/actuator/prometheus` or `/internal/monitor/**`, whatever the backend
version: the metrics' labels once carried customers' Google ID tokens. (The current backend code
also refuses them without a superadmin or the monitor token, but that only helps once it is
deployed.) `/actuator/health` stays open: it shows only `{"status":"UP"}`, and status checks call it.

**1a. nginx.** Install the map, which tells every API block which paths are closed:

```bash
sudo cp docs/ops/nginx/conf.d/dithari-api-closed-paths.conf /etc/nginx/conf.d/
```

In every server block that forwards to the backend (the `api.buyology.online` block from step 0,
and any dev API block), add these lines at server level, above its first `location`:

```nginx
    # /actuator (except /actuator/health) and /internal never answer from outside (docs/ops).
    if ($dithari_api_closed) {
        return 404;
    }
```

Then `sudo nginx -t && sudo systemctl reload nginx`.

**1b. HAProxy**, only if step 0 showed a frontend that receives the API's public requests. In that
frontend, before its `use_backend` or `default_backend` lines:

```haproxy
    # /actuator (except /actuator/health) and /internal never answer from outside (docs/ops).
    http-request deny deny_status 404 if { path,url_dec -m reg -i ^/+(internal|actuator)([/;.]|$) } !{ path -m str /actuator/health }
```

Then `sudo haproxy -c -f /etc/haproxy/haproxy.cfg && sudo systemctl reload haproxy`. HAProxy's own
checks of the backends (`option httpchk`) go straight to each server, not through a frontend.

**1c. Cloudflare**, zone `buyology.online`: Security → WAF → Custom rules → Create rule. Name
`Block backend internals`, Edit expression, paste:

```
(starts_with(lower(http.request.uri.path), "/internal")) or (starts_with(lower(http.request.uri.path), "/actuator") and lower(http.request.uri.path) ne "/actuator/health")
```

Action Block, placed first. Under Rules → Settings, "Normalize incoming URLs" must be on, so `%61`,
`//` and `/./` are resolved before the rule looks.

**Check.** On the conf server, before Cloudflare (the API block's address from step 0; for a block
on 443, replace `http://127.0.0.1:<port>` with `--resolve api.buyology.online:443:127.0.0.1 -k
https://api.buyology.online` and drop the `Host` header):

```bash
curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: api.buyology.online' 'http://127.0.0.1:<port>/actuator/prometheus'   # 404
curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: api.buyology.online' 'http://127.0.0.1:<port>/Actuator;x/env'        # 404
curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: api.buyology.online' 'http://127.0.0.1:<port>/internal/monitor/audit-events'  # 404
curl -s -H 'Host: api.buyology.online' 'http://127.0.0.1:<port>/actuator/health'                                       # {"status":"UP"}
```

From anywhere:

```bash
curl -s -o /dev/null -w '%{http_code}\n' https://api.buyology.online/actuator/prometheus             # 403
curl -s https://api.buyology.online/actuator/prometheus | grep -c 'been blocked'                    # 1: Cloudflare's block page
curl -s -o /dev/null -w '%{http_code}\n' https://api.buyology.online/internal/monitor/audit-events   # 403
curl -s https://api.buyology.online/actuator/health                                                 # {"status":"UP"}
```

Sentinel's exposed-path checks repeat these every five minutes.

## Step 2: publish the API as api.dithari.com

The same app: no new deployment. nginx on the conf server serves a second name with the same
locations as `api.buyology.online`, published through the conf-server tunnel.

**2a. Cloudflare, zone `dithari.com`, first.** Rules belong to one zone, so the new name would
skip everything the `buyology.online` zone does for the API.

- Security → WAF → Custom rules → Create rule, `Block backend internals`, Block, placed first. This
  one names the API host, so no store path can ever match it:

  ```
  (http.host eq "api.dithari.com") and (starts_with(lower(http.request.uri.path), "/internal") or (starts_with(lower(http.request.uri.path), "/actuator") and lower(http.request.uri.path) ne "/actuator/health"))
  ```

- Every other rule the `buyology.online` zone applies to `api.buyology.online` (WAF custom rules,
  rate limiting rules, bot settings): recreate it here with the host changed to `api.dithari.com`.
- Rules → Settings → "Normalize incoming URLs" on; SSL/TLS → Edge Certificates → "Always Use HTTPS"
  on; Network → "IP Geolocation" on (step 4 needs it).

**2b. Share the API's locations,** so the two names cannot drift apart. In the `api.buyology.online`
server block from step 0, move everything into a new file `/etc/nginx/snippets/dithari-api-locations.conf`
except these lines, which stay in the block: `listen`, `server_name`, every `ssl_*`, `access_log` and
`error_log`, `set_real_ip_from`, `real_ip_header`, `real_ip_recursive`, and the `if
($dithari_api_closed)` lines from step 1. In the block, where the moved lines were:

```nginx
    include /etc/nginx/snippets/dithari-api-locations.conf;
```

Then `sudo nginx -t && sudo systemctl reload nginx`, and check that `api.buyology.online` answers as
before:

```bash
curl -s https://api.buyology.online/actuator/health                                          # {"status":"UP"}
curl -s -o /dev/null -w '%{http_code}\n' https://api.buyology.online/api/countries/active    # 200
```

**2c. The server block.** Port 8085 must be free (`sudo ss -ltnp 'sport = :8085'` prints nothing).

```bash
sudo cp docs/ops/nginx/sites-available/api.dithari.com /etc/nginx/sites-available/
sudo ln -s /etc/nginx/sites-available/api.dithari.com /etc/nginx/sites-enabled/
sudo nginx -t && sudo systemctl reload nginx
curl -s -H 'Host: api.dithari.com' http://127.0.0.1:8085/actuator/health                                      # {"status":"UP"}
curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: api.dithari.com' http://127.0.0.1:8085/actuator/prometheus  # 404
curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: api.dithari.com' http://127.0.0.1:8085/api/countries/active # 200
```

**2d. Tunnel and DNS.** Zero Trust → Networks → Tunnels → `conf-server` → Public Hostname (newer
dashboards call it a published application route) → Add: subdomain `api`, domain `dithari.com`,
type HTTP, URL `127.0.0.1:8085`. Cloudflare creates the proxied DNS record for it. If the form
refuses because an `api` record exists, delete that record in the `dithari.com` zone first.

**2e. Certificate.** Nothing to install. Visitors get Cloudflare's edge certificate: SSL/TLS → Edge
Certificates must show one covering `*.dithari.com` (Universal SSL covers `dithari.com` and
`*.dithari.com`), status Active. Between Cloudflare and nginx the traffic goes through the tunnel,
so the origin needs no certificate.

```bash
curl -sv -o /dev/null https://api.dithari.com/actuator/health 2>&1 | grep -E 'subject:|issuer:|HTTP/'
curl -s -o /dev/null -w '%{http_code}\n' https://api.dithari.com/actuator/prometheus    # 403 (Cloudflare)
curl -s -o /dev/null -w '%{http_code}\n' https://api.dithari.com/api/countries/active   # 200
```

**2f. CORS.** The backend checks the calling page's origin, not the API's own name, so
`api.dithari.com` needs no CORS entry of its own. Every page that will call it must be on the
lists the backend already uses: `CORS_ALLOWED_ORIGINS` for every caller, `DASHBOARD_ALLOWED_ORIGINS`
for staff sign-in, `DISTRIBUTOR_ALLOWED_ORIGINS` for distributor sign-in. They are lines in the
backend's settings file on both web servers, `/opt/buyology-ecommerce-be/secrets/backend.env`, not
GitHub secrets ([server-env.md](server-env.md)). To change one: edit the line on web-app-1 and on
web-app-2 identically, keeping what is there (comma-separated, no spaces, no trailing slash, inside
the single quotes), compare the two fingerprints, then Actions → CI/CD Pipeline → Run workflow on
`main`. That deploys whatever `main` holds with the new values, so take a database backup first if
`main` has commits that are not deployed yet. Check each origin:

```bash
for origin in https://dashboard.dithari.com https://dithari.com; do
  echo "$origin"
  curl -s -o /dev/null -D - -X OPTIONS https://api.dithari.com/api/countries/active \
    -H "Origin: $origin" -H 'Access-Control-Request-Method: GET' \
    | grep -i -E '^access-control-allow-(origin|credentials)'
done
# A listed origin prints itself and "access-control-allow-credentials: true"; a missing one prints nothing.
```

**2g. Move the frontends, one at a time.** Each person signs in once more afterwards: the refresh
cookie belongs to the API's name.

- Dithari dashboard: `VITE_API_BASE_URL=https://api.dithari.com` in `.env` on both web servers, then
  rebuild (its DEPLOY.md, step 5).
- Dithari store: `NEXT_PUBLIC_API_BASE=https://api.dithari.com` in `/opt/dithari-store/.env` on both
  web servers, then `sudo bash scripts/docker-deploy.sh` on each (`NEXT_PUBLIC_` values are built in;
  the store's content policy follows the setting).
- Distributor dashboard: `NEXT_PUBLIC_DISTRIBUTOR_API_BASE=https://api.dithari.com`, then rebuild.

These stay on `api.buyology.online`, and keep working because both names serve the same app: the
mobile apps (the address is built into installed apps), webhook URLs registered with Paymob
(`PAYMOB_NOTIFICATION_URL`), Stripe and Quiqup, links in emails already sent, and Sentinel's probes.
Move any of them later, one at a time.

**Undo:** delete the public hostname in the tunnel (its DNS record goes with it), then
`sudo rm /etc/nginx/sites-enabled/api.dithari.com && sudo nginx -t && sudo systemctl reload nginx`,
and point the frontends back.

## Step 3: one server block per store address

`nginx/sites-available/dithari-store` replaces the single `dithari.com *.dithari.com` block (the
file the store's DEPLOY.md created; step 0 shows its real name) with one block each for
`dithari.com` (with `www`, which the store redirects itself), `sa.`, `az.` and `in.dithari.com`,
all on `127.0.0.1:8086`, plus a default block that answers 404 to any other name. All of them start
with region routing off.

```bash
sudo cp docs/ops/nginx/snippets/dithari-store-proxy.conf \
        docs/ops/nginx/snippets/dithari-store-geo-off.conf \
        docs/ops/nginx/snippets/dithari-store-geo-on.conf /etc/nginx/snippets/
sudo cp docs/ops/nginx/sites-available/dithari-store /etc/nginx/sites-available/dithari-store
sudo nginx -t && sudo systemctl reload nginx
```

The new blocks set every proxy header themselves instead of including `proxy_params.conf`: nginx
sends a header twice when it is set twice, so an include followed by an overwrite of the same
header does not overwrite it. If the old block had the store's status-page lines (`error_page` and
the maintenance switch from the store's DEPLOY.md), add them to each new block.

**Check** on the conf server. While the private-preview password is on, the store answers every
address with its 401 password page, which proves the request reached it:

```bash
for h in dithari.com sa.dithari.com az.dithari.com in.dithari.com; do
  printf '%-16s ' "$h"; curl -s -o /dev/null -w '%{http_code}\n' -H "Host: $h" http://127.0.0.1:8086/
done                                                                                       # 401 each (200 without the password)
curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: www.dithari.com' http://127.0.0.1:8086/  # 308, to https://dithari.com/
curl -s -o /dev/null -w '%{http_code}\n' -H 'Host: api.dithari.com' http://127.0.0.1:8086/  # 404: not a store name
```

**Publish the addresses you open.** For each region that is (or is about to be) switched on in
the Dithari dashboard (Stores → Countries):

- Tunnel `conf-server` → Public Hostname → Add: subdomain `sa` (then `az`, `in`), domain
  `dithari.com`, type HTTP, URL `127.0.0.1:8086`. Add `www` the same way if it is not routed yet.
  Keep the apex's MX and TXT records: they carry the company email.
- Certificate: covered by `*.dithari.com` (step 2e).
- Backend: add `https://sa.dithari.com` (and each other address you open) to `CORS_ALLOWED_ORIGINS`,
  then run the workflow (step 2f).
- While the private-preview password is on: `SITE_GATE_COOKIE_DOMAIN=dithari.com` in
  `/opt/dithari-store/.env` on both web servers, then `sudo docker compose up -d` on each. One
  password entry then covers every store address; without it the region redirects of step 4 ask
  for the password again on each address.

From anywhere: `curl -s -o /dev/null -w '%{http_code}\n' https://sa.dithari.com/` prints 401 while
the password is on.

**Undo:** restore the old file from the step 0 backup, reload, and delete the new tunnel hostnames.

## Step 4: the store's X-Geo-Country header

The store sends each visitor to their own country's store, and shows a "coming soon" page in
countries it does not serve (`docs/region-routing.md` and `proxy.ts` in the store's repository). It
trusts `X-Geo-Country` completely, so only nginx sets it, from Cloudflare's `CF-IPCountry`. Port
3005 answers on the web servers' WireGuard addresses only (`BIND_IP`), so no visitor reaches the
store around nginx.

**Before:**

- Every country switched on in the dashboard has an address that answers (step 3). A visitor
  redirected to an address that does not answer gets an error.
- Zone `dithari.com`: Network → IP Geolocation on (step 2a).
- `SITE_GATE_COOKIE_DOMAIN` is set while the password is on (step 3).
- No Cloudflare "Cache Everything" rule for the store's pages: every region answer is per visitor
  (`Cache-Control: private, no-store`).
- Everyone in a served country is sent to that country's store, the team included: from Baku,
  `dithari.com` then redirects to `az.dithari.com` once Azerbaijan is open, and the UAE store can
  only be seen from the UAE (or with a crawler's user agent, as below).

**One address first.** In `/etc/nginx/sites-available/dithari-store`, in the `dithari.com` block
only, change `dithari-store-geo-off.conf` to `dithari-store-geo-on.conf`, then
`sudo nginx -t && sudo systemctl reload nginx`.

**Check.** While the password is on, sign in to the gate once with a cookie jar (the password is
read without echo and never put on a command line):

```bash
read -rs -p 'Preview password: ' PW; echo
printf '%s' "$PW" | curl -s -c "$HOME/.gate.jar" -o /dev/null \
  --data-urlencode 'password@-' --data-urlencode 'next=/' https://dithari.com/site-access
unset PW

# Your own country's store: 200 from the UAE, or 307 to your store's address from another served
# country (for example "307 https://az.dithari.com/" from Azerbaijan)
curl -s -b "$HOME/.gate.jar" -o /dev/null -w '%{http_code} %{redirect_url}\n' https://dithari.com/
# A forged country header is replaced by Cloudflare's own: the same answer as above, never the
# "not in your region" page
curl -s -b "$HOME/.gate.jar" -H 'CF-IPCountry: US' https://dithari.com/ | grep -c 'not in your region yet'   # 0
# Crawlers are never redirected
curl -s -b "$HOME/.gate.jar" -o /dev/null -w '%{http_code}\n' \
  -A 'Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)' https://dithari.com/          # 200
rm -f "$HOME/.gate.jar"
```

Then from a machine in a country Dithari does not serve (a server in Europe, for example), repeat
the gate sign-in and `curl -s -b "$HOME/.gate.jar" https://dithari.com/ | grep -o 'not in your
region yet'`: it prints the phrase. Without the password, drop the gate lines and `-b`.

**Then the rest:** the same change in the `sa`, `az` and `in` blocks, one reload.

**Undo:** back to `dithari-store-geo-off.conf` in the block, `sudo nginx -t && sudo systemctl
reload nginx`. It takes effect at once.

## After this pack

- The backend keys its rate limits on the client address only once `TRUST_FORWARDED_HEADERS=true`
  (in the backend's settings file, [server-env.md](server-env.md)), with `TRUSTED_PROXIES` set to
  the conf server's WireGuard address and `CLIENT_IP_HEADER` to the header both API blocks
  overwrite with the visitor's address (for
  example `X-Real-IP` from `CF-Connecting-IP`). `application-prod.properties` explains the order.
  Use step 0's `proxy_params.conf` output to see what the `api.buyology.online` block sends today;
  `api.dithari.com` takes the address from `CF-Connecting-IP` through `real_ip_header`.
- Sentinel watches `api.buyology.online`. To watch `api.dithari.com` too, add its health URL and the
  exposed paths of step 1 to `sentinel.config.json` on the Sentinel host.
