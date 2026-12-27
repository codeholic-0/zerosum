#!/usr/bin/env bash
# Creates or updates the outbox connector. Safe to run repeatedly (PUT .../config is idempotent).
set -euo pipefail

cd "$(dirname "$0")/.."            # deploy/
set -a; source .env; set +a

CONNECT_URL="${CONNECT_URL:-http://localhost:8083}"
NAME="zerosum-outbox"

# Substitute ONLY these two variables, so the router's ${routedByValue} is left alone.
CONFIG=$(envsubst '${POSTGRES_USER} ${POSTGRES_PASSWORD}' < connectors/outbox-connector.json.template)

curl -sf -X PUT -H 'Content-Type: application/json' \
  --data "$CONFIG" "$CONNECT_URL/connectors/$NAME/config" | jq '{name, type, tasks}'
