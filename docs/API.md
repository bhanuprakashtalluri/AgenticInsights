# API Overview

Key endpoints and behaviors.

## Employees
- GET `/employees` — list scoped by role; supports filters via `EmployeeQueryService`
- GET `/employees/single` — by id or uuid; ACL enforced
- POST `/employees` — create; ACL via `AccessControlService`
- PUT `/employees/single` — update; ACL via `AccessControlService`
- DELETE `/employees/single` — delete; ACL via `AccessControlService`
- GET `/employees/search` — flexible search; centralized filters

## Recognitions
- GET `/recognitions` — list scoped by role; filters via `RecognitionQueryService`
- GET `/recognitions/single` — by id or uuid
- POST `/recognitions` — create; award points and default PENDING
- PUT `/recognitions/single` — update; recalculates points; applies status transitions
- PATCH `/recognitions/approve` — approve; centralized transition
- PATCH `/recognitions/reject` — reject; uses `ApprovalUtils` for reason
- GET `/recognitions/search` — flexible search
- GET `/recognitions/export.csv|json|toon` — export; centralized filters
- GET `/recognitions/graph` — time series chart; uses `TimeSeriesAggregator`

## Chatbot
- POST `/api/chatbot/message` — multi-turn flows; uses extraction pipeline; ACL enforced in employee mutations
- GET `/api/chatbot/history` — conversation history

## Response Envelope (planned)
- Standardize `{ data, meta?, error? }` across controllers
- Add GlobalExceptionAdvice for consistent error mapping


