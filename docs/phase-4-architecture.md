# Phase 4 architecture and implementation plan

## Milestone 4.0 findings

The checked-out application already loads a validated User Directed Putaway LPN-entry configuration from PostgreSQL and renders it in Flutter. Phase 4 adds an authenticated execution path alongside that pilot. The existing pilot remains a baseline for comparing renderer behavior.

| Area | Implemented and reusable | Change or gap |
| --- | --- | --- |
| Spring Boot and API | Java 21, Maven, Spring MVC, Spring Security, Jackson, Flyway, PostgreSQL, Actuator and OpenAPI. `LpnEntryPilotEndpoint` imports from a local file at startup and exposes the authenticated, development-only `GET /api/v1/pilot/lpn-entry/versions/{versionId}`. | Add the RF session and action APIs. Introduce an application principal carrying customer and connection permissions before enabling execution. Current development HTTP Basic authenticates the pilot. The production profile exposes only health endpoints. |
| Configuration persistence | `LpnEntryPilot` uses Spring's `JdbcClient`, networknt schema validation and SHA-256 deduplication. Flyway V1 creates `lpn_pilot_capture` and `lpn_pilot_configuration` with separate JSONB payloads and a capture foreign key. | Add a scoped configuration catalog and publish/version resolution as needed. The current checkout has no general connection, transaction, publication, audit or session tables, and no JPA entities or repositories. Keep the JDBC path until a concrete persistence need justifies a change. |
| Import and mapping | `LpnEntryMapper` allowlists the two-row Putaway LPN prompt, sanitizes the capture and produces a `Page → Content → TextInput` tree. PostgreSQL version `1` came from capture `1`, has schema revision `flexi-inferred-1` and contains `textLPN`. | Introduce a reusable recursive mapper for observed RF components. Isolate runtime extraction from sanitization. The capture retains Oracle tag `iblpn` and barcode metadata, while the stored renderer JSON currently has neither a WMS binding nor a declarative action. |
| Schema | The supplied inferred Flexi schema is Draft 2020-12. It defines recursive nodes, IDs, input flags, case conversion, length and script-oriented hooks. It permits extra properties. | Retain the legacy schema for the pilot. Define a strictly validated, separately versioned declarative execution envelope after review. Legacy script hooks and WebService definitions carry no execution authority. |
| Flutter components | `ScreenConfig` parses `Page`, `Content`, `Div` and `TextInput`. `ScreenRenderer` recurses through the tree. `_ScanField` supports editing, case conversion, length and required validation, keyboard-wedge Enter and first-editable-field focus. | Extract component event dispatch. Add allowlisted menu, button, control and dialog renderers as captured contracts become available. The current component switch is the starting point for a registry. |
| Flutter data and navigation | `ConnectionScreen` uses `StatefulWidget`, loads a single development snapshot via `screen_api.dart` and pushes the renderer with `Navigator`. The HTTP client is bounded and short-lived per load. | Add a session controller and a persistent runtime screen host using the same state management style. Use a reusable, bounded backend HTTP client. Replace manual backend login in runtime mode with approved app sign-in. |
| Oracle integration | Captured Putaway request and response examples support several post-initialization encodings. | Implement an adapter boundary, isolated session state, request builder, response processors, controlled recovery and independent outcome verification. See the [Oracle RF contract review](oracle-rf-contract.md). |

### Verified baseline

The Compose PostgreSQL instance reported Flyway V1 applied successfully. A database read and an authenticated pilot API request returned the stored `USER_DIRECTED_PUTAWAY_LPN_ENTRY` configuration and `textLPN` field. Draft 2020-12 validation passed against the stored configuration. The field is required, editable, uppercase and limited to 30 characters. The existing Android emulator run rendered this version through the PostgreSQL-backed API.

The Milestone 4.0 Maven rerun passed all five existing integration tests against PostgreSQL Testcontainers. The prior Flutter verification passed four tests, including the live pilot API smoke test. Neither suite executes Oracle RF actions.

## Proposed architecture

```mermaid
flowchart LR
    Renderer["Flutter renderer and scan field"] --> Dispatcher["Event dispatcher and runtime host"]
    Dispatcher <--> API["Authenticated application RF API"]
    API --> Session["Authorized session service and action coordinator"]
    Session --> Client["Oracle adapter and bounded HTTP client"]
    Client <--> Oracle["Oracle WMS RF"]
    Session --> Resolver["Response processor, screen resolver and runtime merger"]
    Resolver --> API
    Resolver <--> Catalog["PostgreSQL configuration catalog"]
    Session --> Ledger["PostgreSQL action ledger and audit"]
```

PostgreSQL owns reusable layouts and allowed application bindings. Oracle owns business validation, live field state, navigation and inventory. Flutter owns unsubmitted edits, UI presentation and generic events. Confirm that the approved Oracle native OAuth architecture permits the proposed backend mediation and token custody before implementing the live adapter.

## Backend module design

| Module | Responsibility |
| --- | --- |
| Application sign-in and connection access | Resolve the authenticated subject and customer from Spring Security. Check the caller's connection and facility authorization on each relevant operation. Resolve destinations from authorized server configuration. The sign-in design depends on the existing identity provider and vendor token-custody requirements. |
| `WmsAuthenticationProvider` and `WmsRfAdapter` | Isolate confirmed vendor authentication, initialization, exchange and close operations. Use a mock adapter for independent development, with synthetic tokens and sanitized captured response shapes. A reusable live client uses an allowlisted HTTPS target, disables redirects and automatic RF action retries, and enforces response size and time budgets. |
| `RfSessionService` and `RfSessionStore` | Own opaque application session IDs, subject/customer/connection scope, expiration and current RF state. Initially use bounded in-memory storage with per-session serialization and cleanup, behind a store interface. Keep authentication references and vendor session credentials server-side. Support `INITIALIZING`, `ACTIVE`, `PROCESSING`, `AWAITING_INPUT`, `AWAITING_DIALOG_RESPONSE`, `RECOVERY_REQUIRED`, `EXPIRED`, `CLOSED` and `FAILED` as applicable. |
| `RfActionCoordinator`, `RfActionRegistry` and `WmsRequestBuilder` | Validate ownership, current status, revision, event and permitted component or control. Resolve vendor fields and action codes against current authoritative state before building the request. Validate length, read-only status and other supported input constraints on the server. Wire encodings must come from verified contracts. |
| `WmsResponseProcessor` | Parse and classify supported responses and commit session context changes atomically with the new revision. Preserve row order and return separate typed descriptions for menus, pages, dialogs, expiration and unsafe or unknown responses. Keep raw Oracle envelopes and vendor identifiers inside the backend. |
| `ScreenResolver` and `ScreenStateMerger` | Look up a compatible published configuration in connection/facility/company/transaction scope. Use stable structural signatures and verify every actionable binding. When there is no compatible version, render only supported live components with known semantics, or pause with a recovery message. Any saved discovery remains a draft. |
| `RfActionLedger` and audit service | Reserve an action record before dispatch using a unique session/request key, then record the result separately. Capture status, timing and safe error categories without full payloads, barcode input or vendor secrets. Keep the replay response in bounded authorized session storage while it is usable. Return a recovery decision when the saved outcome cannot be safely replayed. |

Serialize requests per session and use a revision check inside that guard. A known exact replay returns its recorded outcome. Reusing a request ID for a different action conflicts. An unresolved prior dispatch, timeout after possible delivery, or crash between downstream execution and state commit moves the session to `RECOVERY_REQUIRED` and requires authorized reconciliation. A new request ID cannot bypass that state. These safeguards must be exercised before enabling the first inventory-changing TEST action. In-memory sessions imply a single app instance initially and explicit recovery after restart. Multi-instance support requires distributed ownership, locking and durable state design.

## Flutter changes

- Keep `ScreenConfig`, recursive rendering and the text-field widget. Pass typed runtime field state and a generic event callback into the widget. A session controller applies the backend's latest state and revision. Widgets stay free of vendor request logic.
- Add an allowlisted event dispatcher for `onSubmit`, `onClick`, `onBarcodeScan`, `onControlKey` and `onDialogResponse`. `onChange`, `onFocus`, `onBlur` and `onLoad` can drive declared local behavior as supported. Start with RF submit, menu selection, control key, dialog response, local validation, set value and set focus. A scanner value and its configured Enter or Tab terminator produce one logical action with one request ID. Suppress duplicate triggers and further input while processing.
- Add typed menu, dialog, ready and recovery views. A single runtime host replaces or updates the screen using the server response. For the same screen, live values and focus govern the committed state. Preserve compatible local edits only when policy and the latest authoritative state explicitly allow it. On a different screen, key text controllers by screen identity and component ID so prior LPNs and locations cannot carry over.
- Use the server's current focus, required, read-only and supported enabled/visible flags to regulate actionability. For live properties that are absent or ambiguous, require a verified default before enabling an action. Render only server-supplied dialog actions with confirmed wire encodings. Acknowledge through the backend when required.

### Declarative extension and compatibility

Keep the existing Flexi `Page` tree and pilot GET response. Add an execution envelope that can pair configuration with separately validated binding records and runtime state. For the first screen, a server-managed binding associates `textLPN` with verified live tag `iblpn` and an allowlisted submit event. Flutter receives allowed event descriptors by component ID. Oracle tags and vendor action codes remain server-side. Configuration versions and runtime revisions have independent lifecycles. A legacy page without verified active bindings can still render, with execution unavailable. No schema file changes are part of this milestone.

## Database changes

V1 and the data it created remain intact. Use additive Flyway migrations after approval with scoped IDs, audit privileges and retention appropriate to TEST data.

- Add a connection/catalog model only where required. Store environment, allowlisted endpoint alias, authorization scope and a secret-manager reference. Add logical screen identity, versions, tenant/connection scoping and one active published version per compatible variant. Promote the pilot version only after binding review. Attribute new records to authorized operators.
- Add `rf_session_audit` for lifecycle and scope, and `rf_action_logs` for the minimum durable dispatch/result ledger. A unique `(application_session_id, request_id)` prevents a second reservation. A safe keyed fingerprint or equivalent matching mechanism distinguishes conflicting reuse without persisting the barcode. Use UTC timestamps and safe status/error codes. Keep an unresolved dispatch detectable after a restart.
- Add `rf_execution_errors` or `rf_screen_transitions` only when the audit record cannot meet the diagnostic need. Observed transitions are for reporting. Keep vendor credentials, vendor session IDs and complete live payloads out of configuration and audit tables.

## Proposed application REST contracts

Use authenticated JSON over HTTPS. Names below are application routes. The vendor request properties are documented separately.

| Method and path | Request and success |
| --- | --- |
| `POST /api/v1/rf/sessions` | `{ "connectionId": 1 }`. Server derives identity and authorizes the connection. Return HTTP 201 with the application session ID and initial snapshot once established. |
| `GET /api/v1/rf/sessions/{sessionId}` | Return HTTP 200 with authorized session status, current revision and expiry metadata. |
| `POST /api/v1/rf/sessions/{sessionId}/navigate` | `{ "requestId": "...", "screenRevision": 1, "transactionCode": "USER_DIRECTED_PUTAWAY" }`. Resolve permitted choices only from live menus and verify each resulting state. Stop for dialogs, ambiguities or operator input. Return the latest snapshot. Use the same sequencing protections as actions. |
| `POST /api/v1/rf/sessions/{sessionId}/actions` | Accept `requestId`, `screenId`, `screenRevision`, `componentId`, `event`, and typed event `value` when applicable. For menu/control/dialog actions accept only an opaque action ID from the current snapshot. Validate it server-side. Return the new snapshot and outcome category. |
| `GET /api/v1/rf/sessions/{sessionId}/screen` | Read the latest authorized snapshot without issuing another WMS request. |
| `DELETE /api/v1/rf/sessions/{sessionId}` | Close the local session and clear its sensitive state. Call vendor termination if the approved contract supports it. Return HTTP 204 when local closure is confirmed. Record any independently unresolved remote close. |

An illustrative submission after the engine has loaded the LPN screen:

```json
{
  "requestId": "856aa6fa-91c4-42c2-8b0d-d26f21f8695a",
  "screenId": "USER_DIRECTED_PUTAWAY_LPN_ENTRY",
  "screenRevision": 3,
  "componentId": "textLPN",
  "event": "onSubmit",
  "value": "TEST-LPN"
}
```

An illustrative screen snapshot shape for the application:

```json
{
  "sessionId": "application-session-id",
  "status": "AWAITING_INPUT",
  "responseType": "SCREEN",
  "screenId": "USER_DIRECTED_PUTAWAY_LPN_ENTRY",
  "screenRevision": 3,
  "configurationVersion": 1,
  "configuration": {
    "type": "Page",
    "properties": {"id": "USER_DIRECTED_PUTAWAY_LPN_ENTRY", "title": "User Directed Putaway"},
    "children": [{
      "type": "Content",
      "children": [{"type": "TextInput", "properties": {"id": "textLPN", "label": "LPN:"}}]
    }]
  },
  "runtimeState": {
    "focusedComponent": "textLPN",
    "fields": {"textLPN": {"value": "", "required": true, "readOnly": false}},
    "allowedEvents": [{"componentId": "textLPN", "event": "onSubmit"}]
  }
}
```

Use RFC 9457 Problem Details for application failures, with stable codes such as `STALE_SCREEN`, `ACTION_IN_PROGRESS`, `REQUEST_ID_CONFLICT`, `INVALID_INPUT` and `RECOVERY_REQUIRED`. Map stale/conflicting requests to HTTP 409, semantically invalid input to 422, absent/out-of-scope session IDs to 404 as appropriate for access concealment, and expired owned sessions to 410. A returned Oracle business dialog is a successfully received RF snapshot and remains pending acknowledgment. When an action may have reached Oracle, report the recovery state and `UNKNOWN` outcome with safe guidance to inspect current state. The client must avoid an automatic retry.

## Implementation sequence and review gates

| Milestone | Deliverable and evidence required to advance |
| --- | --- |
| 4.0 | Current code/data inventory, gap analysis, proposed changes, captured protocol evidence and missing contract checklist. Review this plan before implementation. |
| 4.1 | Confirm app identity, TEST Oracle authentication and initialization, then build the adapter interface and in-memory session boundary. Test two isolated mock users and expiry. Verify a TEST sign-in and initial menu only after explicit approval and confirmed contract. |
| 4.2 | Add generic menu parsing and permission-aware selection. Verify the actual TEST route to LPN entry, resolve stored version and focus, and exercise mismatches and unauthorized paths. |
| 4.3 | Wire component events and dispatcher into the existing renderer. Test keyboard-wedge input and one backend request per submission against a mock. |
| 4.4 | Build the confirmed request encoders and typed response processors. Establish per-session locking, request reservations, stale revision rejection and uncertainty handling here before enabling a mutating action. |
| 4.5 | Merge live state and resolve published/unknown screens. Drive navigation from the response. Test same-screen updates, focus, read-only enforcement and incompatible structures. |
| 4.6 | Render Oracle dialogs and verify each supported acknowledgment, confirmation or cancellation encoding against actual TEST captures. |
| 4.7 | With an approved TEST LPN and destination, exercise valid and invalid inputs, any extra prompts and independent read-only verification of inventory location. Capture sanitized references for review. |
| 4.8 | Exercise retries, delayed responses, expiry, request races and recovery. Measure frontend dispatch/render, app HTTP, backend build/parse/merge, configuration DB read, Oracle round trip and total latency. Publish sample size, environment, and observed p50/p95. |
| 4.9 | Run LPN Inquiry against the same engine using separate captured configuration and any genuinely generic new components. |

Each milestone ends in review. Service and Flutter tests use sanitized fixtures and a mock transport. Live tests require an explicit TEST environment, controlled data, and authorization for the specific operations. TEST execution, performance measurements and warehouse outcome verification remain future evidence.
