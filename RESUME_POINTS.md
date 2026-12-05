# Resume points (verified scope)

- Built a Java 21/Spring Boot wallet and billing REST API backed by PostgreSQL/Flyway, with integer-paise balances, transactional transfers, ordered row locking, idempotency, and a balanced double-entry ledger.
- Implemented invoice/payment/refund state transitions, signed webhook verification, duplicate/out-of-order handling, reconciliation discrepancy reports, and verified retry recovery when the simulated provider accepts payment but local persistence rolls back.
- Added stateless JWT/BCrypt authentication, role and resource ownership checks, PostgreSQL outbox delivery, idempotent event receipts, Actuator metrics, and structured correlation logging.
- Automated database, API, security and deterministic concurrency tests; final verification ran 48 tests with no failures/errors and three Docker-only skips (see `PROJECT_STATUS.md`).
- Documented Docker Compose, CI, OpenAPI, Postman, architecture, data model, interview answers, repeatable concurrency checks and a standard-library HTTP load script.
