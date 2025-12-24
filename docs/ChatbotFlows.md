# Chatbot Flows

Covers multi-turn behavior and follow-up handling.

## Flow Patterns
- Employee create: pin intent/object; extract names; auto-generate email; prompt missing fields; resume
- Employee update: parse specific phrases (e.g., change manager), resolve targets, apply ACL via AccessControlService
- Employee delete/promote/demote: resolve employee; apply ACL; perform action; return normalized item
- Recognition type create/update/delete: enforce manager/admin; prompt follow-ups if missing

## Follow-up State
- `ChatHistoryService.PendingCreate` holds entities, pendingType, and awaiting fields
- `PendingFlowService` resumes with pinned intent/object and normalization


