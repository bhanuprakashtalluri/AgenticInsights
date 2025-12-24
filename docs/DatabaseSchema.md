# Database Schema

High-level schema for core entities. Adjust names to match your actual JPA mappings.

## Tables

### employees
- id (BIGINT, PK)
- uuid (UUID, nullable)
- first_name (VARCHAR)
- last_name (VARCHAR)
- email (VARCHAR UNIQUE)
- role (VARCHAR) — employee | teamlead | manager | admin
- unit_id (BIGINT, nullable)
- manager_id (BIGINT, FK → employees.id, nullable)
- joining_date (DATE, nullable)
- created_at (TIMESTAMP, nullable)

Indexes
- ix_employees_email (UNIQUE)
- ix_employees_unit (unit_id)
- ix_employees_manager (manager_id)

### recognition_types
- id (BIGINT, PK)
- uuid (UUID, nullable)
- type_name (VARCHAR UNIQUE)
- created_by (BIGINT, FK → employees.id, nullable)
- created_at (TIMESTAMP)

Indexes
- ix_recognition_types_name (UNIQUE)

### recognitions
- id (BIGINT, PK)
- uuid (UUID, nullable)
- sender_id (BIGINT, FK → employees.id)
- recipient_id (BIGINT, FK → employees.id)
- type_id (BIGINT, FK → recognition_types.id)
- category (VARCHAR)
- level (VARCHAR) — e.g., bronze | silver | gold
- award_points (INT)
- message (TEXT)
- sent_at (TIMESTAMP)
- approval_status (VARCHAR) — PENDING | APPROVED | REJECTED
- rejection_reason (VARCHAR, nullable)

Indexes
- ix_recognitions_sender (sender_id)
- ix_recognitions_recipient (recipient_id)
- ix_recognitions_type (type_id)
- ix_recognitions_status (approval_status)
- ix_recognitions_sent_at (sent_at)

## Relationships
- Employee (manager_id) → Employee (id) [self-reference]
- Recognition (sender_id) → Employee (id)
- Recognition (recipient_id) → Employee (id)
- Recognition (type_id) → RecognitionType (id)
- RecognitionType (created_by) → Employee (id)

## Notes
- UUIDs optional: some endpoints accept id or uuid interchangeably
- Enforce referential integrity with ON DELETE RESTRICT on recognitions; avoid orphaning

