# Endpoints Catalog

A comprehensive list of endpoints with headers, params, bodies, and example values.

Note: Example values are representative; adapt to your dataset. If you have seed scripts, plug exact ids/type names.

## Conventions
- Auth: Bearer token in `Authorization: Bearer <JWT>`
- Content: `Content-Type: application/json`
- Response envelope (planned): `{ data, meta?, error? }`

---
## Employees

### GET /employees
Headers:
- Authorization: Bearer <token>
Query Params:
- page (int, default 0)
- size (int, default 20)
- role (string, optional)
- managerId (long, optional)
- unitId (long, optional)
Example:
```
GET /employees?page=0&size=10&role=teamlead
Authorization: Bearer eyJ...
```

### GET /employees/single
Query Params:
- id (long, optional) OR uuid (uuid, optional)
Example:
```
GET /employees/single?id=101
```

### POST /employees
Body:
```
{
  "firstName": "John",
  "lastName": "Doe",
  "email": "john.doe@company.com",
  "role": "employee",
  "unitId": 10,
  "managerId": 5,
  "joiningDate": "12/02/2025"
}
```

### PUT /employees/single
Query Params:
- id (long) OR uuid (uuid)
Body:
```
{
  "role": "teamlead",
  "managerId": 7
}
```

### DELETE /employees/single
Query Params:
- id (long) OR uuid (uuid)
Example:
```
DELETE /employees/single?id=101
```

### GET /employees/search
Query Params:
- id (long, optional)
- uuid (uuid, optional)
- name (string, optional)
- unitId (long, optional)
- role (string, optional)
- managerId (long, optional)
Example:
```
GET /employees/search?name=Jane&role=manager
```

---
## Recognitions

### GET /recognitions
Headers:
- Authorization: Bearer <token>
Query Params:
- page (int, default 0), size (int, default 20)
- senderId (long, optional)
- recipientId (long, optional)
Example:
```
GET /recognitions?page=0&size=20&recipientId=101
Authorization: Bearer eyJ...
```

### GET /recognitions/single
Query Params:
- id (long) OR uuid (uuid)
Example:
```
GET /recognitions/single?uuid=3f2b5b45-1b49-4b2e-8d1a-1c5a3b5a9abc
```

### POST /recognitions
Body:
```
{
  "senderId": 5,
  "recipientId": 101,
  "recognitionTypeId": 3,
  "category": "teamwork",
  "level": "gold",
  "message": "Outstanding support during release",
  "sentAt": "2025-12-02T11:11:00Z",
  "awardPoints": 100
}
```

### PUT /recognitions/single
Query Params:
- id (long) OR uuid (uuid)
Body:
```
{
  "category": "leadership",
  "level": "silver",
  "message": "Great initiative",
  "approvalStatus": "APPROVED"
}
```

### PATCH /recognitions/approve
Query Params:
- id (long) OR uuid (uuid)
Example:
```
PATCH /recognitions/approve?id=2001
```

### PATCH /recognitions/reject
Query Params:
- id (long) OR uuid (uuid)
Body (optional) or Query:
```
{
  "reason": "Insufficient context"
}
```
Example:
```
PATCH /recognitions/reject?id=2002&reason=Duplicate
```

### GET /recognitions/search
Query Params:
- id (long, optional)
- uuid (uuid, optional)
- name (string, optional)
- unitId (long, optional)
- typeId (long, optional)
- points (int, optional)
- role (string, optional)
- status (string, optional)
- category (string, optional)
Example:
```
GET /recognitions/search?status=APPROVED&category=teamwork&unitId=10
```

### GET /recognitions/export.csv
Query Params:
- recipientId, senderId, role, status, category, managerId, days
Example:
```
GET /recognitions/export.csv?days=30&status=APPROVED
```

### GET /recognitions/export.json
Same params as CSV.

### GET /recognitions/export.toon
Same params as CSV.

### GET /recognitions/graph
Query Params:
- id, uuid, name, unitId, role, sender, receiver, manager, category, points, status, type
- groupBy (days|weeks|months|years), iterations (int)
Example:
```
GET /recognitions/graph?groupBy=months&iterations=12&status=APPROVED
```

---
## Chatbot

### POST /api/chatbot/message
Headers:
- Authorization: Bearer <token>
Body:
```
{ "message": "Promote Jane Doe" }
```

### GET /api/chatbot/history
Headers:
- Authorization: Bearer <token>
Example:
```
GET /api/chatbot/history
Authorization: Bearer eyJ...
```


