#!/usr/bin/env bash
set -euo pipefail

# Bounded post-deploy health check for the PayLink Docker Compose stack.
# Targets (matching docker-compose.yml):
#   - PayLink app actuator:    http://localhost:8080/actuator/health
#   - Mock ElectroCo biller:   http://localhost:8081/health
#   - Mock AquaCo biller:      http://localhost:8082/health
#   - Mock TopUpNet biller:    http://localhost:8083/health
#   - Apache Kafka (KRaft):    localhost:29092 via kafka-topics.sh --list

MAX_RETRIES="${HEALTHCHECK_MAX_RETRIES:-30}"
SLEEP_SECONDS="${HEALTHCHECK_SLEEP_SECONDS:-3}"

APP_HEALTH_URL="http://localhost:8080/actuator/health"
ELECTROCO_HEALTH_URL="http://localhost:8081/health"
AQUACO_HEALTH_URL="http://localhost:8082/health"
TOPUPNET_HEALTH_URL="http://localhost:8083/health"
KAFKA_HOST="localhost"
KAFKA_PORT="29092"

check_http() {
  local url="$1"
  curl -fsS --max-time 5 "${url}" >/dev/null 2>&1
}

check_kafka() {
  if ! (exec 3<>"/dev/tcp/${KAFKA_HOST}/${KAFKA_PORT}") >/dev/null 2>&1; then
    return 1
  fi
  MSYS_NO_PATHCONV=1 docker compose exec -T kafka \
    /opt/kafka/bin/kafka-topics.sh --bootstrap-server "localhost:${KAFKA_PORT}" --list >/dev/null 2>&1
}

wait_for_check() {
  local name="$1"
  shift
  local attempt=1

  while [[ "${attempt}" -le "${MAX_RETRIES}" ]]; do
    if "$@"; then
      echo "[OK] ${name} is healthy (attempt ${attempt}/${MAX_RETRIES})"
      return 0
    fi
    if [[ "${attempt}" -lt "${MAX_RETRIES}" ]]; then
      sleep "${SLEEP_SECONDS}"
    fi
    attempt=$((attempt + 1))
  done

  echo "[FAIL] ${name} did not become healthy after ${MAX_RETRIES} attempts" >&2
  return 1
}

FAILED_CHECKS=()

if ! wait_for_check "PayLink Actuator (${APP_HEALTH_URL})" check_http "${APP_HEALTH_URL}"; then
  FAILED_CHECKS+=("PayLink Actuator (${APP_HEALTH_URL})")
fi

if ! wait_for_check "Mock ElectroCo (${ELECTROCO_HEALTH_URL})" check_http "${ELECTROCO_HEALTH_URL}"; then
  FAILED_CHECKS+=("Mock ElectroCo (${ELECTROCO_HEALTH_URL})")
fi

if ! wait_for_check "Mock AquaCo (${AQUACO_HEALTH_URL})" check_http "${AQUACO_HEALTH_URL}"; then
  FAILED_CHECKS+=("Mock AquaCo (${AQUACO_HEALTH_URL})")
fi

if ! wait_for_check "Mock TopUpNet (${TOPUPNET_HEALTH_URL})" check_http "${TOPUPNET_HEALTH_URL}"; then
  FAILED_CHECKS+=("Mock TopUpNet (${TOPUPNET_HEALTH_URL})")
fi

if ! wait_for_check "Apache Kafka KRaft (${KAFKA_HOST}:${KAFKA_PORT})" check_kafka; then
  FAILED_CHECKS+=("Apache Kafka KRaft (${KAFKA_HOST}:${KAFKA_PORT})")
fi

if [[ "${#FAILED_CHECKS[@]}" -gt 0 ]]; then
  echo "Health check failed for: ${FAILED_CHECKS[*]}" >&2
  exit 1
fi

echo "All PayLink services are healthy."
exit 0
