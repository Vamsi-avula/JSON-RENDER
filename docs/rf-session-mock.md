# RF session API with the mock adapter

An authenticated development user can open a mock RF session and choose
**User Directed Putaway** or **Inbound Shipment Receiving** under **Inbound**.
Connection `1` is the synthetic mock connection.
In User Directed Putaway, enter an LPN to open its location screen. Submit a
destination, then look up the same LPN again to see the simulated new location.
Mock locations are held in memory for the running backend.

## Run the API

Load the development database settings, start PostgreSQL, and import the LPN
capture as described in the [README](../README.md). Then enable the mock explicitly.

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev \
  -Dspring-boot.run.arguments="--wms.rf.mock.enabled=true"
```

This API uses the existing development HTTP Basic credentials. Set a test
password through `SPRING_SECURITY_USER_PASSWORD` or use the development
password printed by Spring Boot. Keep the demo on loopback when using HTTP.
The mock routes are disabled by default and under the production profile.

## Exercise the lifecycle

The examples require Bash, curl and jq. Change the base port if necessary.
Curl prompts for the development password. The CSRF endpoint returns
its header name and token and issues the cookie needed for writes.

```bash
base=http://localhost:8080/api/v1/rf
journal=$(mktemp -d)
trap 'rm -f -- "$journal/cookies"; rmdir -- "$journal"' EXIT

csrf=$(curl -fsS --user user --cookie-jar "$journal/cookies" "$base/csrf")
csrf_header=$(jq -r '.headerName' <<< "$csrf")
csrf_token=$(jq -r '.token' <<< "$csrf")

opened=$(curl -fsS --user user --cookie "$journal/cookies" \
  -H "$csrf_header: $csrf_token" -H 'Content-Type: application/json' \
  -d '{"connectionId":1}' "$base/sessions")
jq . <<< "$opened"
id=$(jq -r '.session.sessionId' <<< "$opened")

curl -fsS --user user "$base/sessions/$id"
curl -fsS --user user "$base/sessions/$id/screen"
curl -fsS --user user --cookie "$journal/cookies" \
  -X DELETE -H "$csrf_header: $csrf_token" "$base/sessions/$id"
```

| Request | Result |
| --- | --- |
| `POST /api/v1/rf/sessions` | HTTP 201, a `Location` header, session metadata with `mode: MOCK`, and the initial menu |
| `GET /api/v1/rf/sessions/{id}` | HTTP 200 with status, revision, creation and expiry timestamps |
| `GET /api/v1/rf/sessions/{id}/screen` | HTTP 200 with the current mock screen at revision `1` |
| `POST /api/v1/rf/sessions/{id}/menu-choice` | HTTP 200 with the next screen. Send the current `screenRevision` and the selected item's `choice`. |
| `POST /api/v1/rf/sessions/{id}/putaway-entry` | HTTP 200 with the next putaway screen. Send the current `screenRevision` and the scanned or typed `value`. |
| `DELETE /api/v1/rf/sessions/{id}` | HTTP 204 for the owner, then HTTP 404 on later reads |

Writes without CSRF return HTTP 403. Sessions owned by someone else and
unconfigured connections return HTTP 404. Owned expired sessions return 410
for a short retention period. Capacity limits return 429. Session responses
use `Cache-Control: no-store`.

## Implementation boundaries

- `RfSessionController` authenticates through Spring Security, validates the
  request and maps errors to Problem Details.
- `RfSessionService` resolves the supported connection, calls the
  `RfSessionAdapter` boundary, enforces ownership and returns safe application
  DTOs. The opaque mock provider context stays inside the store.
- `InMemoryRfSessionStore` synchronizes access and caps the store at 256 entries
  and four active sessions per user. Sessions expire 15 minutes after creation
  by default. Demo expiration is configurable through
  `wms.rf.mock.ttl-seconds`. Expired provider state is removed on the next
  store operation, and the expiry marker is retained for up to one minute.
  Session state is scoped to one process.
- `RfSessionConfiguration` wires the synthetic adapter in opt-in mock
  mode. See the [separate TEST3 adapter setup](rf-session-oracle-test.md)
  for live TEST initialization and confirmation.

The mock Inbound list defaults to the order in the supplied capture. Set
`WMS_RF_MOCK_INBOUND_ITEMS` to a comma-separated list to change the labels and
order, including labels for future screens. Keep the corresponding menu
labels to exercise both supported pages. A menu item receives a `choice`
when its destination is supported. Flutter uses that field to enable the row.
