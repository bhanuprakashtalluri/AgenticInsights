# MyTeam API Agent

A Spring Boot backend and lightweight UI for employee and recognition management, with a chatbot interface. The project centralizes common logic for authorization, ID/UUID resolution, data extraction, normalization, and query filtering to reduce redundancy and improve robustness.

## Quick Overview
- Domain: Employees, Recognitions, Recognition Types
- Key features:
  - Centralized ACLs (admin-owner behavior; manager/teamlead rules)
  - Unified id/uuid resolution, approval/rejection reason handling
  - Centralized recognition points and status transitions
  - Shared query/filter services (server-side filtering planned)
  - Chatbot multi-turn flows with pinned intent/object and follow-ups
  - Time series aggregation for graphs

## Core Modules
- Controllers: `EmployeeController`, `RecognitionController`, `ChatbotController`
- Services/Utils:
  - `AccessControlService` — authorization decisions
  - `EmployeeResolutionService` — robust employee/manager resolution (exact, inferred email, fuzzy)
  - `RecognitionBusinessService` — award points and status transitions
  - `RecognitionQueryService` / `EmployeeQueryService` — centralized filter logic
  - `IdOrUuidResolver` — unified id/uuid lookup
  - `ApprovalUtils` — approval/rejection reason extraction
  - `ParamUtils` — normalization and safe parsing
  - `TimeSeriesAggregator` — bucketing for charts

## Docs Map
See the `docs/` folder for detailed topics:
- `docs/Architecture.md`
- `docs/ExtractionPipeline.md`
- `docs/AccessControl.md`
- `docs/EmployeeResolution.md`
- `docs/QueryFiltering.md`
- `docs/ChatbotFlows.md`
- `docs/API.md`
- `docs/DatabaseSchema.md` (new)
- `docs/EndpointsCatalog.md` (new)
- `docs/ChatbotAgent.md` (new)

## Getting Started

Build and run:

```bash
./gradlew clean build
./gradlew bootRun
```

UI (React app in `myteam-ui`):

```bash
cd myteam-ui
npm install
npm start
```

## Try It (API quick calls)
- List employees:
```bash
curl -H "Authorization: Bearer <token>" "http://localhost:8080/employees?page=0&size=10"
```
- Create recognition:
```bash
curl -X POST -H "Content-Type: application/json" -H "Authorization: Bearer <token>" \
  -d '{"senderId":5,"recipientId":101,"recognitionTypeId":3,"category":"teamwork","level":"gold","message":"Outstanding support","sentAt":"2025-12-02T11:11:00Z","awardPoints":100}' \
  "http://localhost:8080/recognitions"
```
- Chatbot message:
```bash
curl -X POST -H "Content-Type: application/json" -H "Authorization: Bearer <token>" \
  -d '{"message":"Promote Jane Doe"}' \
  "http://localhost:8080/api/chatbot/message"
```

## Roadmap (short)
- Move filters to Spring Data Specifications (server-side)
- Add GlobalExceptionAdvice + standardized response envelope
- Strengthen LLM extraction pipeline and normalization service
- Add OpenAPI, DTO validation, and helper unit tests

## Troubleshooting
- Check logs in `server.log`
- Verify role mappings if access is denied
- For export/graph endpoints, ensure artifacts directories exist
