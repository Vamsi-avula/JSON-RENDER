# Milestone 2.1 architecture

## Architectural style

WMS Platform is a modular monolith: one Spring Boot process and one PostgreSQL database, divided into business-capability packages. This keeps local operation and transactions straightforward while preventing controllers, persistence, and transformation logic from becoming coupled.

## Module responsibilities

| Module | Responsibility |
|---|---|
| `connection` | WMS instance metadata and secret references, never secret values |
| `transaction` | Application-owned warehouse transaction catalog |
| `capture` | Manual and future automated sanitized RF response capture |
| `transformation` | Classification, sanitization, runtime-state classification, and generic transformation |
| `screen` | Logical RF screen identity and configuration retrieval |
| `version` | Draft, publish, archive, rollback, comparison, and concurrency control |
| `validation` | Version-aware JSON Schema validation |
| `audit` | Security and configuration lifecycle audit events |
| `config` | Framework, serialization, security, and OpenAPI configuration |
| `exception` | RFC 9457 Problem Details mapping |
| `common` | Small cross-module primitives with no business ownership |

Controllers delegate to services. Services own transactions and business rules. Repositories only provide persistence access. DTOs form API boundaries; JPA entities are not exposed directly.

```text
HTTP controllers -> application services -> domain/entity model -> repositories -> PostgreSQL
                              |                       ^
                              +-> validation          |
                              +-> transformation -----+
```

Raw captures remain separate from reusable screen configuration. Session state is sanitized or classified before metadata is hashed. Future live WMS sessions remain a separate runtime concern.

Milestone 2.1 establishes build, configuration, security defaults, database connectivity, observability, and packaging. Milestone 2.2 adds the ERD, Flyway DDL, entities, repositories, constraints, and indexes after review. Final mappings remain blocked on the standard schema and real sanitized Oracle samples.
