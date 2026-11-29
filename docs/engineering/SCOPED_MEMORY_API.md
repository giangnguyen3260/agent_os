# Scoped memory API

Enable the routes with `agentos.memory.enabled=true`. They require a current organization ADMIN session. Mutations use the usual CSRF checks. All response bodies are private and explicitly marked no-store.

The base path is `/api/v1/organizations/{org}/memory`. POST accepts `scope` and `content` plus the IDs below. Content is literal operational text, limited to 8,000 characters.

| Scope | Required IDs |
| --- | --- |
| ORGANIZATION | None |
| TEAM | teamId |
| MISSION | teamId, missionId |
| TASK | teamId, missionId, taskId |
| AGENT | teamId, agentId |

GET on the collection lists active entries with optional `scope` and exclusive UUID cursor `after`. GET on an entry returns its latest revision, including archived entries. PATCH takes `expectedRevision` and `content`. DELETE takes `expectedRevision` as a query parameter and archives the entry. Stale revisions return 409. GET on `/{id}/versions` returns revision, content, and actor in descending order with optional exclusive revision cursor `before`. Lists return at most 50 records per request.

This slice provides the human-admin storage API. UI, retention policies, agent-facing access, knowledge documents, and execution context retrieval remain separate deliverables.
