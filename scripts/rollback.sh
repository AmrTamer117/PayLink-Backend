#!/usr/bin/env bash
set -euo pipefail

# Restores the previous PayLink backend image (:previous) and restarts Docker Compose
# without rebuilding images and without removing volumes (PostgreSQL and Kafka data stay intact).

APP_SERVICE="app"

if [[ -n "${PAYLINK_APP_IMAGE:-}" ]]; then
  APP_IMAGE="${PAYLINK_APP_IMAGE%:*}"
else
  PROJECT_NAME="$(docker compose config | awk '/^name:/ {print $2; exit}' | tr -d '\r')"
  if [[ -z "${PROJECT_NAME}" ]]; then
    echo "[ERROR] Could not resolve Docker Compose project name from docker-compose.yml." >&2
    exit 1
  fi
  APP_IMAGE="${PROJECT_NAME}-${APP_SERVICE}"
fi

PREVIOUS_IMAGE="${APP_IMAGE}:previous"
TARGET_IMAGE="${APP_IMAGE}:latest"

if ! docker image inspect "${PREVIOUS_IMAGE}" >/dev/null 2>&1; then
  echo "[ERROR] Cannot roll back: previous image '${PREVIOUS_IMAGE}' does not exist." >&2
  echo "Tag a known-good image as '${PREVIOUS_IMAGE}' before deploying a new build." >&2
  exit 1
fi

echo "[INFO] Retagging '${PREVIOUS_IMAGE}' -> '${TARGET_IMAGE}'..."
docker tag "${PREVIOUS_IMAGE}" "${TARGET_IMAGE}"

echo "[INFO] Restarting Docker Compose without rebuilding and without deleting volumes..."
docker compose up -d --no-build
docker compose up -d --no-build --force-recreate "${APP_SERVICE}"

echo "[OK] Rollback completed for service '${APP_SERVICE}' using '${PREVIOUS_IMAGE}'."
exit 0
