# /etc/nginx/sites-available/api.dithari.com on the conf server, linked into sites-enabled
# (docs/ops/README.md, step 2).
#
# The same backend as api.buyology.online, under a dithari.com name, published through the
# conf-server Cloudflare tunnel. The dashboards' and the store's refresh cookie is then a
# same-site cookie, which Safari and other browsers that block third-party cookies keep.
#
# Needs, from steps 1 and 2b:
#   /etc/nginx/conf.d/dithari-api-closed-paths.conf   (defines $dithari_api_closed)
#   /etc/nginx/snippets/dithari-api-locations.conf    (the API's locations, shared with the
#                                                       api.buyology.online server block)
server {
    # Only the tunnel reaches this: it listens on 127.0.0.1, and Cloudflare adds HTTPS.
    listen 127.0.0.1:8085;
    server_name api.dithari.com;

    # cloudflared connects from this machine, so take the visitor's address from the header
    # Cloudflare sets. $remote_addr, and every X-Real-IP or X-Forwarded-For the shared locations
    # build from it, is then the visitor's, as the backend's ClientIpResolver expects once
    # TRUST_FORWARDED_HEADERS is on.
    set_real_ip_from 127.0.0.1;
    set_real_ip_from ::1;
    real_ip_header CF-Connecting-IP;

    # /actuator (except /actuator/health) and /internal never answer from outside (step 1).
    if ($dithari_api_closed) {
        return 404;
    }

    include /etc/nginx/snippets/dithari-api-locations.conf;
}
