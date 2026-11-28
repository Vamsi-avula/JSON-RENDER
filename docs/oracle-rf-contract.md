# Oracle Redwood Mobile RF contract review

Phase 4, Milestone 4.0. This document records capture-level evidence and the conditions for implementing the production adapter.

## Evidence

- The supplied *Oracle WMS RF User Directed Putaway Transaction Guide* and *Oracle WMS RF Transaction JSON Payloads* ZIP describe seven exchanges. Pair 01 is reconstructed, and pairs 02–07 are directly paired. The archive passed its integrity check.
- The guide cites Oracle's 26C [Get Next rwmobile Page](https://docs.oracle.com/en/cloud/saas/warehouse-management/26c/owmre/get-next-rwmobile-page.html) and [Custom App Login](https://docs.oracle.com/en/cloud/saas/warehouse-management/26c/owmre/steps-to-login-via-a-custom-app-that-uses-the-redwood-mobile-api.html) pages. The cloud proxy returned HTTP 403 for both pages. The guide's account of native OAuth authorization-code support is secondary evidence. The tenant's supported login and token-custody requirements still need primary documentation and an approved TEST trace.
- The original trace contains response bodies. It omits HTTP status and headers, login and exact root menu, and independently verified inventory results. Later operator-supplied TEST3 startup evidence below closes part of that gap. Placeholder session values are suitable for fixtures. Other captured values still require sanitization before they become shared fixtures.

## Later TEST3 startup evidence

The operator reported HTTP 200 for a Basic-authenticated POST with the body
`{}` to the same RF endpoint. The first observed response contained a
top-level `htmlrfid` and `clientid`, and a `dialog` containing the
`yesno` prompt that warns another session for the same username will end.
The operator confirmed that choosing Yes sends the following four fields.

```json
{"htmlrfid":"<server-retained-session>","keyboard_input":"","action_keys":"A","focus_tag":""}
```

The operator also supplied the resulting `mainmenu` envelope. Its ordered
options are Manufacturing, Inbound, Outbound, Inventory, and RF Direct
Allocation, with a focused `main-menu-choice` entry. The adapter retains
the returned session context and uses the latest response. The published
documentation and general native OAuth requirements still need separate review.
No Oracle No, Cancel, or logout encoding was confirmed.

## Observed request wire format

The guide identifies `POST /wms/lgfapi/v10/htmlrf/get_next_rwmobile_page` on the tenant's configured base URL. All seven files use exactly four keys with string values. The table lists observed encodings after RF session initialization. Empty strings are significant. No authentication header was captured.

| Action | `keyboard_input` | `action_keys` | `focus_tag` | Capture and evidence |
| --- | --- | --- | --- | --- |
| Open Inbound submenu | Menu index as a string | `""` | `main-menu-choice` | 01 proposed pairing. Exact starting root menu missing. |
| Choose Putaway from Inbound | The selected live `menu_button.value.index` as a string | `""` | `main-menu-choice` | 05 produced the LPN-entry page. Index `"5"` appears in the captured menu. Pair 02 used that index and produced a different outcome, so the client must follow the current response. |
| Submit LPN | Entered test value as a string | `""` | `iblpn` | 06 produced a location-entry page titled User Directed Putaway. The Postman capture establishes the wire value. The application's scanner and typed input can both feed that validated field-action path. |
| Submit destination | Entered test value as a string | `""` | `locn-barcode` | 07 returned to LPN entry. The response has no explicit confirmation or transaction reference. |
| Acknowledge an information dialog | `""` | `A` | `""` | 03 acknowledged the observed info dialog and returned RMA Receiving. Applies to that observed dialog case. |
| Back from receiving page | `""` | `W` | `ibdock` | 04 returned to the Inbound menu. Availability and focus are read from the live page. |

The fourth key, `htmlrfid`, represents the server-side RF session context in every observed request. Obtain it from the documented initialization path, retain it across requests, and handle any documented rotation atomically with current state. The redacted fixture cannot prove whether it rotates. The response includes `clientid`, but none of the captured action requests sends it. Keep any confirmed session identifiers server-side and check credential and session continuity before each action.

| Operation | Evidence needed before production support |
| --- | --- |
| Native sign-in and broader authentication support | The confirmed TEST3 pilot uses Basic. Other deployments still require the applicable Oracle release docs and approved token custody before adding another authentication mode. |
| Refresh a root menu | The initial exchange and the Yes result are captured for the pilot. A separate refresh operation remains unverified. |
| Facility and company selection | Obtain approved TEST authorization, selection steps, and before/after response samples. |
| Other dialog confirmation and cancellation | Startup replacement Yes and the captured information acknowledgment use `A` in their respective cases. Other prompts and `allow_cancel: true` require their own verified request encodings. |
| RF session termination and expiry | Confirm the wire operation, effects of control key `X`, and expiration/error responses. Close the application session locally while the vendor termination contract is unresolved. |
| Unknown outcome reconciliation | Identify an approved read-only inventory or transaction-history verification path and how a TEST destination input maps to the actual location identity. |

## Observed response shapes

| Type | Fields and treatment |
| --- | --- |
| `mainmenu` | Read optional tenant context from `content.headers`. Parse `ctrl_keys` and the nested row arrays in `page_content`. Per-menu choices use `menu_button.value.name` and `value.index`. Preserve row order and use the current focus tag and available choices. |
| `page` | Parse `headers`, `ctrl_keys` and nested rows. An `entry` may expose `tag`, `value`, `focus`, `required`, `readonly`, `max_length`, `force_caps` and barcode metadata. Field labels and current values stay distinct from field bindings. |
| `dialog` | The captured `info` dialog has `dialog_type`, `dialog_message`, `required`, `allow_cancel`, `focus` and `value` directly under `content`. It has no page rows. The observed message is “No such dock,” from the receiving detour. Invalid-LPN and invalid-location dialogs still need their own TEST fixtures. |
| Other or malformed | Stop dispatch, show a recovery state, and record sanitized diagnostics. |

All three observed response types carry envelope `type`, `content`, `htmlrfid`, and `clientid`. On a page, compare ordered row/component structure and stable field tags within the connection, facility, company and transaction scope. RMA Receiving also contains `iblpn`. Both Putaway pages share a title. The LPN prompt has a label row and a single `iblpn` entry, while the location prompt has additional rows and a `locn-barcode` entry. Compare identity independently from runtime values and focus.

Transport receipt, Oracle business validation, a navigation change, and an independently verified inventory outcome are separate facts. Pair 07 supports navigation back to the LPN prompt. A safe client reports inventory completion only after the approved read-only verification confirms the actual location, and pauses on uncertain outcomes. No live WMS calls were made in this review.
