# PayLink Backend

Bill-payment and digital wallet backend built with Java 21, Spring Boot, PostgreSQL, Docker, and GitHub Actions.

## Quick Start (Docker Compose)

1. Start the application and database:
~~~bash
docker compose up --build
~~~

2. Verify health status:
~~~bash
curl http://localhost:8080/actuator/health
~~~

Phase 1 DevOps pipeline verified.
