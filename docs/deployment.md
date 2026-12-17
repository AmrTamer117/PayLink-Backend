# PayLink Deployment & Rollback Runbook

## Docker Compose Stack Overview

`docker-compose.yml` builds and runs the PayLink backend (`app`, container `paylink-app`) alongside PostgreSQL 16 (`db`), Apache Kafka 3.9.0 in KRaft mode (`kafka`), and the three mock billers (`mock-electroco`, `mock-aquaco`, `mock-topupnet`):

| Service | Container Name | Published Host Port | Health Check |
|---|---|---|---|
| `app` | `paylink-app` | `8080` | `http://localhost:8080/actuator/health` |
| `mock-electroco` | `paylink-mock-electroco` | `8081` | `http://localhost:8081/health` |
| `mock-aquaco` | `paylink-mock-aquaco` | `8082` | `http://localhost:8082/health` |
| `mock-topupnet` | `paylink-mock-topupnet` | `8083` | `http://localhost:8083/health` |
| `kafka` | `paylink-kafka` | `29092` | `kafka-topics.sh --bootstrap-server localhost:29092 --list` |
| `db` | `paylink-db` | `5432` | `pg_isready` (volume `postgres_data`) |

Because `docker-compose.yml` builds the `app` service from `.` without an explicit `image:` line, Docker Compose names the built backend image `<compose-project>-app:latest` (for example `paylink-backend-app:latest` when checked out in `PayLink-Backend`, or `paylink-github-app:latest` in `PayLink-Github`).

## Automated Deployment & Rollback in CI

On push to `main`, CI job `deploy-local` will tag the currently running backend image as `:previous`, run `docker compose up -d --build`, run `./scripts/healthcheck.sh`, and automatically run `./scripts/rollback.sh` if that health check fails.

## Manual Rollback Procedure

### Precondition

A previously known-good backend image tagged `<compose-project>-app:previous` must already exist in the local Docker daemon (created before the failed deployment). Do **not** run `docker compose down -v` or delete the `postgres_data` / `kafka_data` volumes.

### Exact Manual Rollback Commands

Run these commands from the repository root:

```bash
# 1. Resolve the Compose image name for the `app` service (e.g., paylink-backend-app)
PROJECT_NAME="$(docker compose config | awk '/^name:/ {print $2; exit}')"
APP_IMAGE="${PROJECT_NAME}-app"

# 2. Verify the :previous image exists before attempting rollback
docker image inspect "${APP_IMAGE}:previous" >/dev/null

# 3. Retag :previous back onto :latest
docker tag "${APP_IMAGE}:previous" "${APP_IMAGE}:latest"

# 4. Restart the stack without rebuilding and without deleting volumes
docker compose up -d --no-build
docker compose up -d --no-build --force-recreate app

# 5. Verify PayLink, all three mock billers, and Kafka are healthy
./scripts/healthcheck.sh
```

(The automated script `./scripts/rollback.sh` executes steps 1–4 directly.)

### How to Confirm the Rollback Succeeded

1. `./scripts/healthcheck.sh` prints `[OK]` for PayLink Actuator (`8080`), ElectroCo (`8081`), AquaCo (`8082`), TopUpNet (`8083`), and Apache Kafka KRaft (`29092`), and exits with code `0`.
2. `curl -f http://localhost:8080/actuator/health` returns HTTP `200` with `{"status":"UP"}`.
3. `docker compose ps` shows all services running and healthy.
4. The running `paylink-app` container image ID matches `${APP_IMAGE}:previous`:
   ```bash
   docker inspect --format '{{.Image}}' paylink-app
   docker image inspect --format '{{.Id}}' "${APP_IMAGE}:previous"
   ```
5. PostgreSQL data in volume `postgres_data` remains intact (no migrations or data wiped).
