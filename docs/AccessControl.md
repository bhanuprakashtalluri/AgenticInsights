# Access Control

Centralized in `AccessControlService` to remove redundancy and keep rules consistent.

## Roles
- ADMIN: owner, allowed across units
- MANAGER: limited to their unit; cannot promote to admin or create admin
- TEAMLEAD: limited to their team; cannot promote/create manager/admin; must remain manager of target during updates
- EMPLOYEE: self access for read paths when applicable

## Decisions
- canCreateEmployee(role, actor, reqManagerId, reqUnitId, reqRole)
- canUpdateEmployee(role, actor, target, newManagerId, newUnitId, newRole)
- canDeleteEmployee(role, actor, target)
- canChangeRole(role, actor, target, newRole)

## Usage
- Controllers and ChatbotController call AccessControlService for mutations
- Method-level Spring Security annotations restrict role families

## Admin Semantics
- Admin-as-owner: allowed broadly; optional explicit override flag can be added for audit


