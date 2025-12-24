# Employee Resolution

`EmployeeResolutionService` resolves employees/managers robustly.

## Order
1. Exact email
2. Exact first+last
3. Inferred email (first.last@company.com)
4. Fuzzy (last name Levenshtein <= 2, first name containment)

## Constraints
- Optional unitId constraint
- Optional allowed roles set

## Manager Resolution
- `resolveManager(nameOrEmail, unitHint)` restricts to manager/teamlead/admin roles, optionally scoped to unit

## Integration
- ChatbotController uses resolution for delete/promote/demote flows
- Controllers can use it to process user-supplied names


