# Skills and Tools authority

Agent Studio stores requested Skills and Tools as text. These fields provide description only. Agent Permissions does not resolve the versioned Skill catalog or report Skill assignments as effective authority. Activation Review keeps its existing `TOOL_AUTHORIZATION` check at `UNAVAILABLE`. The default Tool Gateway and the request-only API reject all calls, including requests with populated scope, action and idempotency fields. The opt-in trusted runtime adapter now supports only the pinned local text.metrics v1 operation with current lease and a dedicated scoped grant; see [bounded contract](SCOPED_TEXT_TOOL.md). It is not connected to live model-directed invocation. AgentOS has no registered Skill execution path.

## Authority required before enabling execution

- A Skill assignment must pin a catalog entry and its version to an Agent in the same organization. Before loading it for execution, resolve the assignment and confirm that the version is still eligible. Skill content and its requested capabilities cannot confer Tool access.
- A Tool grant must bind the organization, Agent, catalog/version and exact capability and action, with the permitted resource scope. An authorized administrator issues or revokes the grant. Each new call resolves the current grant and checks the payload against the supported operation, its schema and the granted scope. An unsupported action, unavailable resource, missing or revoked grant, and unknown scope all deny execution.
- The gateway must verify the Agent and Team, accepted plan, current Run/Attempt claim and resource reservation under the [runtime authority contract](RUNTIME_LIFECYCLE_AUTHORITY_CONTRACT.md) before dispatch. An idempotency key identifies a request for replay handling. It provides no authority. Revocation blocks new calls, while an already dispatched action follows the runtime reconciliation rules.
- Verify the first supported action with scoped fixtures covering an exact grant, sibling-scope denial, revoked grant, stale claim and replay. Keep raw payloads and credentials out of denial messages and audit metadata.

The first bounded Tool is text.metrics v1 with Mission/Agent-specific one-hour grants. Its dedicated ADMIN grant API and trusted lease-only runtime adapter do not authorize other Tools or Skills. Resolving an assigned Skill in the runtime and live worker proposal/approval integration remain outstanding.

## Versioned Skill catalog

Enable `agentos.skills.enabled=true` to open the **Skills** page from the workspace dashboard. Workspace administrators can create an instruction Skill, append versions, and assign or remove an exact version for an Agent by ID. Publishing a new version leaves existing assignments pinned. All saved versions remain available for explicit assignment. Skill assignment and removal use the currently observed assigned revision, with zero representing an absent assignment.

Skill records and Agent assignments are confined to one workspace and protected by administrator checks, CSRF for writes and database foreign keys. This catalog stores instructions and assignment records. Agent execution does not resolve these records yet, and Tool permissions continue to follow the independent Tool grant rules.
