# Workspace knowledge documents

Enable the admin library with `agentos.knowledge.enabled=true`. Workspace administrators can open **Tài liệu kiến thức** from the dashboard. The library accepts pasted text and imported UTF-8 `.txt`, `.md`, or `.markdown` content. The browser reads the text locally and sends the reviewed title, format and text on save. Titles are limited to 200 characters and content to 32,000 UTF-16 code units. The screen displays the source as literal text, including Markdown and embedded markup.

The library belongs to one organization. It supports literal case-insensitive title search, active and archived lists, revision history, editing and archiving. The organization scope and fresh ADMIN role are checked for every operation. The API excludes document bodies from collection responses and marks responses as private to the browser session with `Cache-Control: no-store`.

| Method and path below `/api/v1/organizations/{org}/knowledge/documents` | Behavior |
| --- | --- |
| GET collection | Optional `query`, `archived` (default false) and exclusive UUID `after`. Up to 50 summaries. |
| GET `/{id}` | Current revision and archive status. |
| GET `/{id}/versions` | Up to 10 revisions in descending order. Optional exclusive `before`. |
| POST collection | Create from `title`, `format` (`TEXT` or `MARKDOWN`) and `content`. |
| PATCH `/{id}` | Replace title, format and content with an `expectedRevision`. |
| DELETE `/{id}` | Archive with `expectedRevision` in the query string. History stays readable. |

Mutating requests require CSRF. Stale revisions return HTTP 409. Archive is irreversible through this API and adds the final version to the existing history. Knowledge documents have their own storage and are outside the archived Memory cleanup policy. Repository and URL connectors and binary files remain separate deliverables.

## Mission references in OpenAI execution

In a document's **Mission dùng tài liệu** section, an administrator can attach the saved document to a Mission by Team and Mission IDs. A Mission holds up to eight document links and each document can link to up to 50 Missions. Archived documents cannot be newly attached, and existing links can be removed at any time.

- `GET /{id}/missions` reads the document's links.
- `PUT /{id}/missions/{mission}?teamId={team}` attaches the document and `DELETE` on the same path detaches it. Both operations require CSRF and can be repeated safely.

Set `agentos.execution.knowledge-context.enabled=true` to include the latest active versions of linked documents in OpenAI Task and Run preflight. The exact organization, Team and Mission come from the saved execution. Each reference includes document ID, title, format, revision and up to 400 Unicode code points from the beginning of the document, with a truncation marker. References are ordered by document ID and packed into a 4 KiB UTF-8 envelope. A reference that would exceed the envelope is skipped. The provider's existing aggregate request size limits still apply.

The administrator sees exactly which excerpts will be sent. A change to those excerpts or revisions before confirmation invalidates the preview. Once approved, the exact request is retained as part of the execution record. Detaching or archiving a document affects new previews. The feature defaults off. External connectors and search across document bodies remain separate deliverables.
