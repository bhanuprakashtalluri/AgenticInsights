# Extraction Pipeline

Purpose: reliably extract intent, object, and data across operations, handle follow-ups, and normalize inputs.

## Recommended Order
1. LLM Primary Extraction (closed LLM)
2. Regex/Keyword deterministics
3. Open LLM fallback (guarded)
4. Raw data capture (for debug/analytics)
5. Normalization and fuzzy matching application

## Entities
- intent: create/update/delete/promote/demote/approve/reject/list/search/show
- object: employee/employees, recognition/recognitions, recognition_type/recognition_types
- data: fields (ids, uuids, names, dates, unitId, managerId, role, status, category, points, typeId)

## Follow-up and Multi-turn
- Pin intent/object across turns
- Persist conversation state (pendingType, awaiting fields)
- On resume: apply LLM again, then deterministics, then normalization; keep intent/object pinned

## Normalization and Fuzzy
- Name normalization (first/last, case)
- Email inference (first.last@company.com)
- Date parsing (dd/MM/yyyy, dd/MM/yyyy, HH:mm:ss)
- Role/category/status normalization
- Fuzzy thresholds (Levenshtein <= 2; substring containment)

## Integration Points
- ChatbotController: uses ExtractionPipeline and PendingFlowService
- EmployeeResolutionService: uses fuzzy matching and constraints
- RecognitionBusinessService: applies normalized status transitions and points


