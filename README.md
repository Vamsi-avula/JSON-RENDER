# WMS Platform

Configuration-driven Oracle WMS mobile backend. This repository contains the Spring Boot foundation and a development pilot for storing the User Directed Putaway LPN-entry screen.

The application is a modular monolith. Business capabilities remain in one deployable service while package boundaries keep capture, transformation, screen configuration, and version management independently testable. See [the architecture document](docs/architecture.md).

The pilot uses the supplied Flexi schema and the captured LPN-entry response. It stores and retrieves a draft configuration for this one screen.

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

## LPN-entry pilot

Start PostgreSQL and load the development environment as shown above. Then
point the application at the captured Oracle response file
`05_open_putaway/response.json` from the supplied archive.

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev \
  -Dspring-boot.run.arguments="--wms.pilot.capture-file=/absolute/path/response.json"
```

The application logs the saved version ID. With development HTTP Basic
authentication, retrieve the stored configuration. Replace `1` with the
logged ID. Curl prompts for the password.

```bash
curl --fail --user user http://localhost:8080/api/v1/pilot/lpn-entry/versions/1
```

The response includes `versionId`, `captureId`, `schemaRevision`, and the
validated `configuration`. See the [pilot database and mapping design](docs/lpn-entry-pilot.md).

The Android Flutter renderer lives in [mobile/](mobile/README.md). It loads
this configuration and accepts input from a Zebra DataWedge keystroke profile.
It can also start an RF session and navigate from the root menu through
**Inbound → User Directed Putaway** to the saved LPN page.

## Mock RF sessions

The opt-in development session API can create a mock RF session, open
the Inbound menu and LPN page, and close the session. See the
[session setup and API examples](docs/rf-session-mock.md).
The [Oracle TEST3 setup](docs/rf-session-oracle-test.md) describes the separate
Basic-authenticated pilot and the explicit session-replacement confirmation.

## Raw Oracle RF endpoint

In the `dev` profile, set `WMS_RF_RAW_ENABLED=true`,
`WMS_RF_RAW_APPLICATION_USER` to your application login, and
`WMS_RF_RAW_USERNAME` / `WMS_RF_RAW_PASSWORD` to your Oracle credentials.
Optionally set `WMS_RF_RAW_ROUTE_COOKIE` to the value of the
`X-Oracle-HTMLRF-LBS-Route` cookie from Postman (only the value, not the name).
Load these environment variables before starting Spring Boot; `.env` is not
automatically loaded by Maven.

In Postman:

1. Use Basic Auth with your **application** username/password and call
   `GET http://localhost:8080/api/v1/oracle/rf/csrf`.
2. Keep the returned session cookie in Postman's cookie jar. Copy the response's
   `token` into a header named by `headerName` (normally `X-CSRF-TOKEN`).
3. With the same application Basic Auth, cookie, and CSRF header, call
   `POST http://localhost:8080/api/v1/oracle/rf/get-next-rwmobile-page`
   with `Content-Type: application/json` and raw body `{}`.

The backend sends `{}` to the supplied TEST3 Oracle URL, including its double
slash after `simfoods_test3`, and returns Oracle's JSON without screen mapping.
It generates `Authorization: Basic base64(username:password)` from the configured
Oracle credentials, just as Postman does. No separate token-generation call is needed.
Oracle credentials and the route cookie remain on the server.

This endpoint initializes an Oracle RF page; it does not track it through the
existing session API or confirm replacement dialogs. Use a separate Oracle
account when also running the managed RF session workflow. Requests are not
automatically retried. Oracle authentication failures return 502; timeouts return
504; other upstream failures or invalid responses return 502 with sanitized
details. Check Oracle before retrying an uncertain request.
The endpoint is disabled by default and unavailable in production.

## Running tests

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
