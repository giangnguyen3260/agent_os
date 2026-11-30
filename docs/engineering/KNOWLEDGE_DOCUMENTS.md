# Workspace knowledge documents

Enable the admin library with `agentos.knowledge.enabled=true`. Workspace administrators can open **Tài liệu kiến thức** from the dashboard. The library accepts pasted text and imported UTF-8 `.txt`, `.md`, or `.markdown` content. The browser reads the text locally and sends the reviewed title, format and text on save. Titles are limited to 200 characters and content to 32,000 UTF-16 code units. The screen displays the source as literal text, including Markdown and embedded markup.

The library belongs to one organization. It supports literal case-insensitive title search with optional content matching, active and archived lists, revision history, editing and archiving. The organization scope and fresh ADMIN role are checked for every operation. The API excludes document bodies from collection responses and marks responses as private to the browser session with `Cache-Control: no-store`.

| Method and path below `/api/v1/organizations/{org}/knowledge/documents` | Behavior |
| --- | --- |
| GET collection | Optional `query`, `includeContent` (default false), `archived` (default false) and exclusive UUID `after`. Up to 50 summaries. |
| GET `/{id}` | Current revision and archive status. |
| GET `/{id}/versions` | Up to 10 revisions in descending order. Optional exclusive `before`. |
| GET `/{id}/versions/{revision}/download` | Download the exact saved revision as a UTF-8 `.txt` or `.md` attachment. Available for both active and archived documents. |
| POST collection | Create from `title`, `format` (`TEXT` or `MARKDOWN`) and `content`. |
| PATCH `/{id}` | Replace title, format and content with an `expectedRevision`. |
| DELETE `/{id}` | Archive with `expectedRevision` in the query string. History stays readable. |

Mutating requests require CSRF. Stale revisions return HTTP 409. Archiving appends a revision to the existing history. Knowledge documents have their own storage and are outside the archived Memory cleanup policy. Binary files remain a separate deliverable.

## Mission references in OpenAI execution

In a document's **Mission dùng tài liệu** section, an administrator can attach the saved document to a Mission by Team and Mission IDs. A Mission holds up to eight document links and each document can link to up to 50 Missions. Archived documents cannot be newly attached, and existing links can be removed at any time.

- `GET /{id}/missions` reads the document's links.
- `PUT /{id}/missions/{mission}?teamId={team}` attaches the document and `DELETE` on the same path detaches it. Both operations require CSRF and can be repeated safely.

Set `agentos.execution.knowledge-context.enabled=true` to include the latest active versions of linked documents in OpenAI Task and Run preflight. The exact organization, Team and Mission come from the saved execution. Each reference includes document ID, title, format, revision and up to 400 Unicode code points from the beginning of the document, with a truncation marker. References are ordered by document ID and packed into a 4 KiB UTF-8 envelope. A reference that would exceed the envelope is skipped. The provider's existing aggregate request size limits still apply.

The administrator sees exactly which excerpts will be sent. A change to those excerpts or revisions before confirmation invalidates the preview. Once approved, the exact request is retained as part of the execution record. Detaching or archiving a document affects new previews. The feature defaults off.

## Import from a URL

Set `agentos.knowledge.import.allowed-urls` to a comma-separated list of exact HTTPS text or Markdown URLs hosted on trusted public domains. The list defaults to empty. To import a repository document, configure its direct raw-file URL, preferably pinned to a commit. Import accepts public documents. Credentials and automatic refresh are outside this workflow.

**Nạp nội dung từ URL** loads a reviewable draft. It replaces the editor text and format while keeping an existing title. Nothing is persisted until the administrator uses the existing save action. Re-import and save to create a new revision of a changed source. The source URL is not saved.

`POST /url-preview` accepts `{"url":"https://docs.example.com/guide.md"}`. The endpoint checks current organization ADMIN authority and CSRF. It fetches only exact configured URLs over HTTPS, without redirects, URL credentials, query strings, fragments or custom ports. The response must be UTF-8 plain text or Markdown and fit the existing document length limit and a 96,003-byte download limit. The whole fetch is capped at eight seconds. Configure allowlists only for trusted public hosts whose DNS is under trusted control, and use deployment egress rules for the configured destinations.

## Browse approved GitHub files

Set `agentos.knowledge.import.repository-files` to a comma-separated subset of `agentos.knowledge.import.allowed-urls`. Each entry must be a commit-pinned raw GitHub URL for a `.txt`, `.md` or `.markdown` file, in the form `https://raw.githubusercontent.com/{owner}/{repo}/{40-character-commit}/{path}`. The catalog defaults to empty and permits up to 100 files. Entries are visible to administrators in all workspaces, so include only public files intended for shared discovery.

`GET /repository-files` returns repository, commit, path and URL from local configuration. Administrators can filter the catalog and select a file in the Knowledge editor. Fetching a selected file reuses the URL preview endpoint and the same explicit Save action. From a catalog selection, **Đọc cây tệp từ GitHub** discovers text and Markdown files in that public repository at the selected commit. The server resolves the commit's tree SHA using the public GitHub REST API, then requests the recursive tree. It lists at most 200 regular files that meet the import format, path and size limits and marks partial results. Import is available for exact URLs in `allowed-urls`. Discovered paths outside that list can be viewed as names in the tree. For changing content, configure a separate approved URL that serves the latest version.

## Scheduled source synchronization

Set `agentos.knowledge.sync.enabled=true` to enable the server worker. It defaults to false. In a saved document, an administrator can set or remove a synchronization URL in **Đồng bộ nguồn**. It must be present in `agentos.knowledge.import.allowed-urls`. To pick up upstream edits, use an approved URL whose content changes. Commit-pinned URLs continue to resolve to that commit.

The worker checks up to four due documents per sweep (default delay 60 seconds), then schedules each checked document again after 15 minutes. Changed content or format creates a new document version and preserves the title. Network failures retry. Local revision changes, archive, removal of the URL from the allowlist, and loss of the configuring administrator's authority pause the binding. Re-enabling a paused binding accepts the current saved revision as its new baseline. Source fetches run outside database locks and a stale result is discarded when the binding or document changes.

## Search document content

Enable **Tìm cả trong nội dung** to look for a literal substring in either the title or body of the current revision. The active or archived view determines which documents are eligible. The list keeps the selected search scope for subsequent pages, and returns only document summaries. From document history, an administrator can load an older revision into the editor of an active document. Saving uses the current document revision as its concurrency check and appends a new revision with the reviewed draft. Existing history is preserved.

## Restore an archived document

An administrator can open a document from the archived list and confirm **Đưa tài liệu trở lại**. `POST /{id}/restore?expectedRevision={revision}` requires CSRF and an archived current revision. It appends a revision with the same content and returns the document to the active list. Existing Mission links become eligible again. Source synchronization stays paused until re-enabled against the new revision.
