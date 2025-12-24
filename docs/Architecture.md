# Architecture

- Response envelope: standardized (planned)
- Error handling: GlobalExceptionAdvice (planned)
- ID/UUID: centralized in IdOrUuidResolver
- Authorization: centralized in AccessControlService
## Cross-cutting Concerns

- ChatbotController: multi-turn flows; extraction pipeline; calls AccessControlService for ACL during updates/deletes/promote/demote
- RecognitionController: CRUD, approve/reject, search/export/graph; uses RecognitionBusinessService and QueryServices
- EmployeeController: CRUD, search; applies ACL via AccessControlService
## Controllers Responsibilities

- RecognitionType(id, uuid?, typeName, createdBy, createdAt)
- Recognition(id, uuid?, senderId, recipientId, typeId, category, level, awardPoints, message, sentAt, approvalStatus, rejectionReason)
- Employee(id, uuid?, firstName, lastName, email, role, unitId, managerId, joiningDate, createdAt)
## Data Model (high level)

  - TimeSeriesAggregator: time bucketizing for charts
  - ParamUtils: safe parsing and normalization
  - ApprovalUtils: reason extraction for reject
  - IdOrUuidResolver: unified id/uuid lookup
- Utils:
  - RecognitionQueryService / EmployeeQueryService: centralized filtering (server-side planned)
  - RecognitionBusinessService: award points + status transitions
  - EmployeeResolutionService: robust employee/manager resolution
  - AccessControlService: centralized ACL decisions
- Services:
- Controllers: Handle HTTP, call shared services
## Layers

This backend is built with Spring Boot. It organizes domain logic into shared services/utilities and thin controllers. The primary goal is to remove duplication and make behavior consistent.


