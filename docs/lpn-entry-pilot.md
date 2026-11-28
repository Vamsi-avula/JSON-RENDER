# LPN-entry storage pilot

```mermaid
erDiagram
    LPN_PILOT_CAPTURE ||--o{ LPN_PILOT_CONFIGURATION : "first produced"
    LPN_PILOT_CAPTURE {
        bigint id PK
        text capture_hash UK
        jsonb payload
        timestamptz captured_at
    }
    LPN_PILOT_CONFIGURATION {
        bigint version_id PK
        bigint capture_id FK
        text schema_revision
        text configuration_hash
        jsonb payload
        timestamptz created_at
    }
```

The capture stores the allowlisted parts of the observed Oracle response. It
retains the row structure, input binding and barcode options, and omits
session identifiers, environment headers, field contents and focus.
The configuration stores the validated application page. Its capture link
points to the first sanitized capture that produced that configuration.
The configuration ID is the pilot version identifier. PostgreSQL enforces
uniqueness for each schema revision and configuration hash, so reimports
reuse the saved version even when requests overlap.

| Oracle source | Application page | Rule |
| --- | --- | --- |
| `content.headers.page_title` | `Page.properties.title` | Recognize the User Directed Putaway title |
| First row's `label.value` | `TextInput.properties.label` | Use the verified LPN prompt as the input label |
| Second row's `entry.tag` | `TextInput.properties.id` | Recognize `iblpn` and use the application ID `textLPN` |
| `entry.required`, `entry.readonly` | `_required`, `_readOnly` | Preserve booleans |
| `entry.max_length` | `_maxLength` | Preserve the positive integer |
| `entry.force_caps` | `_alterCase` | Use `Uppercase` or `None` |
| `entry.value`, `entry.focus` | Omitted | Runtime state |
| `entry.barcode_types`, `ctrl_keys` | Sanitized capture only | The supplied schema defines no renderer binding for these |

The pilot exposes a development-only read endpoint. Import runs explicitly
from a local file on application startup. The database stores drafts for
the single LPN screen. Tenant scoping, publication and the wider Step 2
tables belong to the broader design.
