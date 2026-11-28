# Oracle TEST3 RF session pilot

This development adapter targets the supplied TEST3 tenant. It initializes an
Oracle RF session and supports the existing-session replacement prompt and
opening **User Directed Putaway** and **Inbound Shipment Receiving** from
the **Inbound** menu.

## Enable the adapter

Start PostgreSQL, import the LPN capture, and configure the application
development login as described in the [README](../README.md). Inject the following environment values through
your approved secret or runtime configuration. Use a dedicated TEST login and
the rotated Oracle password.

| Setting | Purpose |
| --- | --- |
| `WMS_RF_ORACLE_TEST_ENABLED=true` | Select the TEST3 adapter in the `dev` profile |
| `WMS_RF_ORACLE_TEST_APPLICATION_USER` | Exact authenticated application username permitted to use connection `1` |
| `WMS_RF_ORACLE_TEST_USERNAME` | Oracle TEST3 Basic username |
| `WMS_RF_ORACLE_TEST_PASSWORD` | Oracle TEST3 Basic password |
| `WMS_RF_ORACLE_TEST_TTL_SECONDS` | Optional absolute application session lifetime, default `900` |

Use only one adapter at a time. The Oracle and mock modes both remain disabled
in production. The adapter's outbound destination is fixed to the supplied
TEST3 HTTPS endpoint. The cloud environment must allow
`te4.wms.ocs.oraclecloud.com` for a live run.

```bash
mvn spring-boot:run -Dspring-boot.run.profiles=dev \
  -Dspring-boot.run.arguments="--server.address=127.0.0.1"
```

## Initialize and review the response

Authenticate to the **application**. Obtain the CSRF token and its cookie
using the [session API examples](rf-session-mock.md#exercise-the-lifecycle).
Then call `POST /api/v1/rf/sessions` with `{"connectionId":1}`.

The backend sends one Basic-authenticated POST with `{}` to Oracle. The
application response contains an opaque session ID and one of the following
snapshots.

| Oracle returns | Application response |
| --- | --- |
| Observed `mainmenu` | `ACTIVE` session and `MENU` snapshot showing the ordered labels |
| Observed existing-session `yesno` prompt | `AWAITING_DIALOG_RESPONSE` and the warning that Yes ends the other session |
| Other recognizable startup `yesno` prompt | Generic review message with confirmation unavailable |
| Rejected Basic authentication | HTTP 502 with `ORACLE_AUTH_REJECTED` |
| Timeout or uncertain response | Recovery required. Reconcile with Oracle before any further attempt. |

Oracle's `htmlrfid`, `clientid`, menu indexes, and focused field tag stay in
backend memory. In the [Flutter app](../mobile/README.md), choose **Start RF session**
to review the startup prompt or root menu. **Load screen** opens the stored LPN preview.

## Confirm only when replacing the existing session is intentional

Use the authenticated application session ID and current screen revision.
Call `POST /api/v1/rf/sessions/{id}/confirm-replacement` with the same
application authentication, CSRF header and cookie.

```json
{"screenRevision":1,"decision":"YES"}
```

The application sends Oracle's confirmed `A` action with the stored RF
handle and empty keyboard and focus fields. A returned root menu updates
the same application session and advances its screen revision. A stale
revision, concurrent request, or already-resolved prompt cannot dispatch a
second confirmation. The reported Oracle `allowCancel` property describes
the upstream prompt. An Oracle No or Cancel wire format still needs evidence.
Leave the prompt untouched if the other session should remain active.

`DELETE /api/v1/rf/sessions/{id}` clears local state. The Oracle termination
operation is still unknown. If a start or confirmation has an uncertain
outcome, this process blocks further Oracle requests. After reconciling the
account's session in TEST3, an operator can restart the development process
to clear the in-memory recovery flag. Run a single development instance with
this dedicated TEST login.

## Open a screen from Inbound

Select **Inbound** in the root menu, then **User Directed Putaway** or
**Inbound Shipment Receiving**. Each tap sends the current screen revision and the app menu choice to
`POST /api/v1/rf/sessions/{id}/menu-choice`. The backend reads Oracle's focus
tag, choice index, and RF handle from the latest response before dispatching.
The app displays the live Inbound list in order. The backend checks the
initial page returned for each supported choice and loads its matching
layout from PostgreSQL. Flyway installs the receiving and putaway location
layouts. The receiving fields validate input locally.

## Submit the LPN and location

The app submits the focused input to `POST /api/v1/rf/sessions/{id}/putaway-entry`
with the current `screenRevision` and `value`. The backend validates the input
and uses the latest RF handle. It sends the LPN with `focus_tag` `iblpn`, checks
the returned LPN details and location prompt, and then sends the destination
with `focus_tag` `locn-barcode`. Both actions use an empty `action_keys` string.

A location request reserves a row in `oracle_putaway_pending` before dispatch.
The backend clears it after processing the expected return to LPN entry. That
response is the recorded navigation outcome. Verify inventory location in
Oracle WMS. If the response is unclear, the reservation blocks further Oracle
requests even after a restart. After reconciliation in Oracle TEST3, stop the
backend, clear the matching pending row, and restart the development process.

Automated tests use a local HTTP stub and synthetic credentials and session
handles. A real TEST3 check requires network access, rotated credentials, and
an operator who can decide whether to end any other active TEST session.
