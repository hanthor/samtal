#!/usr/bin/env bash
# Live contract check: for each server name, resolve .well-known, then verify the homeserver answers
# /versions and /login and, when it advertises next-gen auth, that /auth_metadata is served.
# Send's sign-in picks OAuth vs SSO vs password from exactly these (LoginMethods.kt); a server that
# fails here cannot be signed in to. Usage: check-homeserver-auth.sh matrix.org [server ...]
set -euo pipefail
fail=0
for server in "$@"; do
  base=$(curl -fsS --max-time 10 "https://$server/.well-known/matrix/client" 2>/dev/null | jq -r '."m.homeserver".base_url // empty' || true)
  base=${base:-https://$server}; base=${base%/}
  echo "== $server -> $base"
  curl -fsS --max-time 10 "$base/_matrix/client/versions" | jq -e '.versions | length > 0' >/dev/null || { echo "FAIL: /versions"; fail=1; continue; }
  flows=$(curl -fsS --max-time 10 "$base/_matrix/client/v3/login" | jq -r '[.flows[].type] | join(",")') || { echo "FAIL: /login"; fail=1; continue; }
  echo "login flows: $flows"
  if curl -fsS --max-time 10 "$base/_matrix/client/v1/auth_metadata" | jq -e '.authorization_endpoint and .token_endpoint and .registration_endpoint' >/dev/null 2>&1; then
    echo "oauth: yes (browser sign-in must use OAuth)"
  elif [[ $flows == *m.login.sso* ]]; then echo "oauth: no, legacy sso"
  elif [[ $flows == *m.login.password* ]]; then echo "oauth: no, password only"
  else echo "FAIL: no usable login method"; fail=1; fi
done
exit $fail
