#!/usr/bin/env bash
# Runs on the server, in its deployment directory, from .github/workflows/deploy-server.yml: pins the release's images,
# pulls them, restarts the stack and waits until every container is healthy.
#
#   deploy.sh BACKEND_IMAGE FRONTEND_IMAGE
#
# The registry login, when the images are private, is the caller's: the workflow logs in before and out after.
set -euo pipefail

[ $# -eq 2 ] || { echo 'usage: deploy.sh BACKEND_IMAGE FRONTEND_IMAGE' >&2; exit 2; }
cd "$(dirname "$0")"
# No absolute path in the message: the workflow's log may be public, and a home directory names its user.
[ -f .env ] || { echo ".env is missing in the deployment directory: the server's settings and secrets live there (see README.md)" >&2; exit 1; }

mkdir -p repos
printf 'CRUISE_BACKEND_IMAGE=%s\nCRUISE_FRONTEND_IMAGE=%s\n' "$1" "$2" > .env.release

compose() { docker compose --env-file .env --env-file .env.release "$@"; }

echo "==> Pulling $1 and $2"
compose pull --quiet

echo "==> Starting"
compose up -d --remove-orphans --wait --wait-timeout "${WAIT_TIMEOUT:-600}"
compose ps

# The previous release's images stay two days, for a rollback; older unused ones go. Volumes are never touched.
docker image prune -af --filter 'until=48h' > /dev/null || true
echo "==> Deployed $1"
