# Chatbot / Agent Deep Dive

Explains how the chatbot interprets messages, extracts entities, handles multi-turn workflows, and enforces authorization.

## Goals
- Reduce friction by extracting intent/object/data from natural language
- Preserve context across turns (pinned intent/object)
- Enforce ACL centrally during mutations

## Pipeline (order)
1. LLM Primary Extraction (closed LLM): parse intent, object, and candidate fields
2. Deterministic regex/keyword extraction: reinforce and fill gaps (ids, dates, names)
3. Open LLM fallback (optional): used when primary fails; guarded with limits
4. Raw data capture: store redacted raw text for debug/analytics
5. Normalization + fuzzy matching: standardize fields; apply fuzzy match thresholds

## Entities
- Intent: create, update, delete, promote, demote, approve, reject, list, search, show
- Object: employees, recognitions, recognition_types
- Data: ids/uuids, names, unitId, managerId, role, status, category, points, typeId, timestamps

## Multi-turn State
- PendingCreate: holds entities, type, awaiting fields
- Resume: pin original intent/object; re-run extraction and normalization; prompt for missing

## Employee Mutations
- Resolution: `EmployeeResolutionService` (exact email → exact name → inferred email → fuzzy)
- ACL: `AccessControlService` (admin-owner, manager/teamlead rules)
- Actions: create/update/delete/promote/demote; respond with normalized item

## Recognition Type Mutations
- Enforce manager/admin roles
- On missing fields (e.g., typeName), prompt follow-up and resume

## Logging and Audit (recommended)
- Log pipeline decisions with confidence and fallback usage
- Redact PII in logs; do not store sensitive free text unredacted
- Audit mutate endpoints with actor/target/before-after

## Configuration
- Fuzzy thresholds: Levenshtein <= 2, substring containment enabled
- Date formats: dd/MM/yyyy and dd/MM/yyyy, HH:mm:ss
- Rate limits: per user/IP; caps on LLM calls duration and size

## Examples
- “Create employee John Doe under Jane Smith in unit 101” →
  - intent=create, object=employees
  - firstName=John, lastName=Doe, managerName=Jane Smith, unitId=101
  - auto email john.doe@company.com
  - ACL: teamlead/manager/admin as per rules
- “Change the manager of John Doe from David Brown to Carol Williams” →
  - intent=update, object=employees
  - employee=John Doe; newManager=Carol Williams; apply ACL

