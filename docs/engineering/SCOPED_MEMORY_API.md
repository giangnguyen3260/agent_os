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

Organization admins can manage records at `/workspace/{org}/memory`, linked from the workspace context page and dashboard. The screen supports scope filters, active records, direct lookup by record ID, revision history, creation, editing and archiving. For scoped records, admins supply the required IDs.

Retention policies and knowledge documents remain separate deliverables.

## Memory in OpenAI execution

Set `agentos.execution.memory-context.enabled=true` to enable Memory retrieval for OpenAI Task and Run starts. It defaults to false and is configured separately from the administrative API. The execution owner and scope come from the stored Task owner or accepted Run plan. Each preview includes eligible active records with their current revision, ordered by Task, Agent, Mission, Team and Organization, then by record ID within each scope. Retrieval considers up to 32 candidates and includes up to eight whole records within a 4 KiB UTF-8 envelope. Oversized records can be skipped. The existing provider request limits still apply.

The outbound request preview shows the selected records as reference data in a user message. The request fingerprint binds its exact content. An included record changing before confirmation requires a new preview. Once a dispatch is accepted, the approved request body is immutable and survives worker restarts. Editing or archiving Memory affects new previews and does not revoke an already approved request. Enable this setting only for workloads where scoped Memory may be sent to the configured OpenAI connection.
