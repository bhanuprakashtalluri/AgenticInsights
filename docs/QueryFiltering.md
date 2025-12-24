# Query Filtering

Centralized filter logic to reduce duplication.

## Services
- `RecognitionQueryService.filter(...)`
- `EmployeeQueryService.filter(...)`

## Supported Filters
- Recognition: recipientId, senderId, role, status, category, managerId, unitId, typeId, points
- Employee: role, managerId, unitId, name

## Server-side (planned)
- Move filters to Spring Data Specifications for DB-side execution
- Ensure stable pagination and add meta in responses


