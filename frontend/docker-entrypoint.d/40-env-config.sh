#!/bin/sh
set -e

# Rewrites the uninterpolated public/env-config.js template (baked into the image at build time)
# in place, substituting the real API_BASE_URL environment variable's value - this is what lets
# one built image be deployed against different backends without a rebuild (eve-004).
# Restricting envsubst's substitution list to just '${API_BASE_URL}' matters: without it,
# envsubst would also try to substitute any other ${...}-shaped text nginx's own config/HTML
# files might contain, which isn't the intent here.
#
# Lives at /docker-entrypoint.d/40-env-config.sh (not a custom ENTRYPOINT) so the stock
# nginx:1.27-alpine image's own entrypoint still runs its 4 built-in /docker-entrypoint.d/ hooks
# (IPv6 listen default, local resolvers, its own generic envsubst-on-templates hook, worker-
# process tuning) and still execs nginx itself afterward, honoring any CMD override - a custom
# ENTRYPOINT that called `exec nginx` directly skipped all of that silently.
envsubst '${API_BASE_URL}' < /usr/share/nginx/html/env-config.js > /tmp/env-config.js
mv /tmp/env-config.js /usr/share/nginx/html/env-config.js
