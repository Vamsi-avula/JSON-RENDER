# WMS Platform

Configuration-driven Oracle WMS mobile backend. This repository currently contains **Milestone 2.1**: the Spring Boot foundation, local PostgreSQL environment, and operational health checks.

The application is a modular monolith. Business capabilities remain in one deployable service while package boundaries keep capture, transformation, screen configuration, and version management independently testable. See [the architecture document](docs/architecture.md).

Milestone 2.1 intentionally does not implement Oracle response mappings, database entities, or business APIs. Those belong to later reviewed milestones and require the standard JSON schema and sanitized Oracle WMS samples.

## Prerequisites

- Java 21 JDK
- Maven 3.9+
- Docker Engine and Docker Compose v2

## Local startup

```bash
cp .env.example .env
docker compose up -d --wait postgres
docker compose ps
set -a
source .env
set +a
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

Verify application and database health:

```bash
curl --fail http://localhost:8080/actuator/health
curl --fail http://localhost:8080/actuator/health/liveness
curl --fail http://localhost:8080/actuator/health/readiness
```

A successful response has HTTP 200 and `{"status":"UP"}`. Stop local infrastructure with `docker compose down`. Add `-v` only when you explicitly intend to delete the database volume.

## Tests

```bash
mvn verify
```

The integration test starts a real PostgreSQL container and verifies that Spring Boot, Flyway, JPA, and the database connection initialize together.

## Environment variables

Copy `.env.example` for local use. Never commit `.env` or real credentials.

| Variable | Purpose | Local default |
|---|---|---|
| `SERVER_PORT` | HTTP port | `8080` |
| `DB_HOST` | PostgreSQL hostname | `localhost` |
| `DB_PORT` | PostgreSQL port | `5432` |
| `DB_NAME` | Database name | `wms_platform` |
| `DB_USERNAME` | Application database user | `wms_platform` |
| `DB_PASSWORD` | Application database password | local-only value |
| `MANAGEMENT_HEALTH_SHOW_DETAILS` | Health detail policy | `never` |

Production uses `SPRING_PROFILES_ACTIVE=prod` and externally managed database credentials. The production HTTP security policy allows the three health endpoints and denies other routes until application authentication is implemented. Readiness checks PostgreSQL connectivity. The local Compose database port binds to loopback.

Hibernate validates the schema, and Flyway manages schema changes.

## Milestone 2.1 acceptance criteria

- Java 21 application compiles and tests pass.
- PostgreSQL starts through Compose and reports healthy.
- The application connects using environment-provided settings.
- Flyway and JPA initialize without Hibernate mutating the schema.
- `GET /actuator/health` returns HTTP 200 with `UP`.
- Development, test, and production profiles are separated.
- Credentials are not committed and `.env` is ignored.
- Architecture and future module boundaries are documented.
