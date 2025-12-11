# Chatbot Capabilities and Curl Test Guide

This document summarizes the current chatbot features and provides ready-to-run curl commands to test them against the backend (port 8080) using session cookies.

## Prerequisites
- Backend running on `http://localhost:8080`
- Frontend dev proxy (optional) already set to `http://localhost:8080` for local dev
- NLP model recommended at `src/main/resources/en-token.bin` (falls back to whitespace tokenization if absent)

## Endpoints
- POST `/api/chatbot/message`
- GET `/api/chatbot/history`
- POST `/api/chatbot/reloadModel` (stub)
- Auth:
  - POST `/api/auth/login`
  - GET `/api/auth/me`

## Capabilities
- Intents via NLP tokenizer (English-only)
  - Show/Search recognitions
  - Create recognitions
  - Approve recognitions (stub reply)
  - Reject recognitions (stub reply)
  - Help/Fallback guidance for unsupported queries

- Filters (natural language)
  - Status: pending, approved, rejected
  - Sender/Recipient:
    - Name fragments via “from”/“of”
    - Email
    - Self references: “sent by me”, “to me”
  - Type keywords: award, kudos, appreciation
  - Level keywords: Gold, Silver, Bronze
  - Scope keywords: team, unit (parsed; role-based scoping applied)
  - Recognition id: “id 123”, “recognition 123”
  - Message capture in quotes: 'single' or "double"

- Role-aware search
  - Employee: sees recognitions sent/received by them
  - Teamlead: recognitions for employees they manage (via managerId approximation)
  - Manager: recognitions within their unit
  - Admin: sees all

- Responses include
  - `reply`: human-readable acknowledgement
  - `filters`: parsed entities
  - `items`: flat list with full details
    - `id`, `uuid`, `recognitionTypeName`, `category`, `level`, `awardPoints`, `senderName`, `recipientName`, `message`, `sentAt` (ms), `approvalStatus`

- Chat history
  - Per-user in-memory (extensible to DB)

## Login and Session
Save cookies to `cookies.txt`, then use them for subsequent requests.

```bash
curl -i -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"username":"alice.smith@company.com","password":"Manager@123"}' \
  http://localhost:8080/api/auth/login
```

Verify the session:

```bash
curl -s -c cookies.txt -b cookies.txt http://localhost:8080/api/auth/me | jq .
```

## Show/Search Examples
- Show all pending recognitions
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show all pending recognitions"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show all approved recognitions
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show all approved recognitions"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show all rejected recognitions
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show all rejected recognitions"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show recognitions sent by me (uses your session email)
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show me all the recognitions sent by me"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show recognitions from a sender by name fragment
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show all recognitions from David"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show recognitions of a recipient by name fragment
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show all recognitions of David"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show recognitions from a sender by email
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show all recognitions from alice@company.com"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show recognitions of a recipient by email
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show all recognitions of alice@company.com"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Show with type/level filters
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"show approved award gold recognitions"}' \
  http://localhost:8080/api/chatbot/message | jq .
```

## Create Examples
- Create recognition by recipient name, type, level, and quoted message
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"quinn hall award gold \"good work keep it going\""}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Create recognition by recipient email
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"award gold to bob.jones@company.com \"Appreciate your help on the release\""}' \
  http://localhost:8080/api/chatbot/message | jq .
```

## Approve/Reject (Stub Replies)
- Approve by id with a message
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"approve recognition 123 with message \"Great work\""}' \
  http://localhost:8080/api/chatbot/message | jq .
```

- Reject by id with a message
```bash
curl -s -c cookies.txt -b cookies.txt \
  -H "Content-Type: application/json" \
  -d '{"message":"reject recognition 123 with message \"Insufficient details\""}' \
  http://localhost:8080/api/chatbot/message | jq .
```

## History and Admin
- Get chat history
```bash
curl -s -c cookies.txt -b cookies.txt \
  http://localhost:8080/api/chatbot/history | jq .
```

- Reload model (stub)
```bash
curl -s -c cookies.txt -b cookies.txt \
  -X POST http://localhost:8080/api/chatbot/reloadModel | jq .
```

## Notes
- Ensure the DB schema contains required fields (e.g., team/unit references) for role-based filtering.
- For production, secure `/api/chatbot/reloadModel` behind an admin role and persist chat history in a DB table.
- Approve/reject actions will be wired to real status updates with role checks in the next iteration.

