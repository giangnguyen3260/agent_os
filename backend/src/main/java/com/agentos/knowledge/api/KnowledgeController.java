package com.agentos.knowledge.api;

import com.agentos.auth.HumanIdentity;
import com.agentos.common.api.ApiResponse;
import com.agentos.knowledge.application.KnowledgeDocuments;
import com.agentos.knowledge.application.KnowledgeGithubTree;
import com.agentos.knowledge.application.KnowledgeMissionAssignments;
import com.agentos.knowledge.application.KnowledgeSourceSync;
import com.agentos.knowledge.application.KnowledgeUrlImport;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "agentos.knowledge.enabled", havingValue = "true")
@RequestMapping("/api/v1/organizations/{org}/knowledge/documents")
public class KnowledgeController {
  public record Edit(
      int expectedRevision, String title, KnowledgeDocuments.Format format, String content) {}

  public record ImportRequest(String url) {}

  private final KnowledgeDocuments documents;
  private final KnowledgeUrlImport urlImport;
  private final KnowledgeGithubTree githubTree;
  private final KnowledgeSourceSync sync;
  private final KnowledgeMissionAssignments assignments;

  public KnowledgeController(
      KnowledgeDocuments documents,
      KnowledgeMissionAssignments assignments,
      KnowledgeUrlImport urlImport,
      KnowledgeGithubTree githubTree,
      KnowledgeSourceSync sync) {
    this.documents = documents;
    this.assignments = assignments;
    this.urlImport = urlImport;
    this.githubTree = githubTree;
    this.sync = sync;
  }

  @GetMapping("/{id}/source-sync")
  public ResponseEntity<ApiResponse<KnowledgeSourceSync.Settings>> sourceSync(
      @PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal HumanIdentity actor) {
    return view(sync.get(org, id, actor));
  }

  @PutMapping("/{id}/source-sync")
  public ResponseEntity<ApiResponse<KnowledgeSourceSync.Settings>> setSourceSync(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam int expectedRevision,
      @RequestBody ImportRequest input) {
    if (input.url() == null) throw new IllegalArgumentException("Source URL is required");
    return view(sync.configure(org, id, actor, expectedRevision, input.url()));
  }

  @DeleteMapping("/{id}/source-sync")
  public ResponseEntity<ApiResponse<KnowledgeSourceSync.Settings>> removeSourceSync(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam int expectedRevision) {
    return view(sync.configure(org, id, actor, expectedRevision, null));
  }

  @GetMapping("/repository-tree")
  public ResponseEntity<ApiResponse<KnowledgeGithubTree.Result>> repositoryTree(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam String repository,
      @RequestParam String commit) {
    return view(githubTree.browse(org, actor, repository, commit));
  }

  @GetMapping("/repository-files")
  public ResponseEntity<ApiResponse<List<KnowledgeUrlImport.RepositoryFile>>> repositoryFiles(
      @PathVariable UUID org, @AuthenticationPrincipal HumanIdentity actor) {
    return view(urlImport.repositoryFiles(org, actor));
  }

  @PostMapping("/url-preview")
  public ResponseEntity<ApiResponse<KnowledgeDocuments.Input>> urlPreview(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody ImportRequest input) {
    return view(urlImport.preview(org, actor, input.url()));
  }

  @ExceptionHandler(KnowledgeUrlImport.Unavailable.class)
  ResponseEntity<Void> sourceUnavailable() {
    return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
        .header("Cache-Control", "no-store")
        .build();
  }

  @ExceptionHandler(KnowledgeUrlImport.Disabled.class)
  ResponseEntity<Void> urlImportDisabled() {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .header("Cache-Control", "no-store")
        .build();
  }

  @GetMapping("/{id}/missions")
  public ResponseEntity<ApiResponse<List<KnowledgeMissionAssignments.Assignment>>> missions(
      @PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal HumanIdentity actor) {
    return view(assignments.list(org, actor, id));
  }

  @PutMapping("/{id}/missions/{mission}")
  public ResponseEntity<ApiResponse<List<KnowledgeMissionAssignments.Assignment>>> attach(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @PathVariable UUID mission,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam UUID teamId) {
    return view(
        assignments.attach(
            org, actor, id, new KnowledgeMissionAssignments.Target(teamId, mission)));
  }

  @DeleteMapping("/{id}/missions/{mission}")
  public ResponseEntity<ApiResponse<List<KnowledgeMissionAssignments.Assignment>>> detach(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @PathVariable UUID mission,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam UUID teamId) {
    return view(
        assignments.detach(
            org, actor, id, new KnowledgeMissionAssignments.Target(teamId, mission)));
  }

  @GetMapping
  public ResponseEntity<ApiResponse<List<KnowledgeDocuments.Summary>>> list(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam(required = false) String query,
      @RequestParam(defaultValue = "false") boolean includeContent,
      @RequestParam(defaultValue = "false") boolean archived,
      @RequestParam(required = false) UUID after) {
    return view(documents.list(org, actor, query, includeContent, archived, after));
  }

  @GetMapping("/{id}")
  public ResponseEntity<ApiResponse<KnowledgeDocuments.Document>> get(
      @PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal HumanIdentity actor) {
    return view(documents.get(org, actor, id));
  }

  @GetMapping("/{id}/versions")
  public ResponseEntity<ApiResponse<List<KnowledgeDocuments.Version>>> history(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam(required = false) Long before) {
    return view(documents.history(org, actor, id, before));
  }

  @GetMapping("/{id}/versions/{revision}/download")
  public ResponseEntity<byte[]> download(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @PathVariable int revision,
      @AuthenticationPrincipal HumanIdentity actor) {
    var version = documents.revision(org, actor, id, revision);
    String suffix = version.format() == KnowledgeDocuments.Format.MARKDOWN ? ".md" : ".txt";
    return ResponseEntity.ok()
        .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"knowledge-" + id + "-v" + revision + suffix + "\"")
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .header("X-Content-Type-Options", "nosniff")
        .body(version.content().getBytes(StandardCharsets.UTF_8));
  }

  @PostMapping
  public ResponseEntity<ApiResponse<KnowledgeDocuments.Document>> create(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody KnowledgeDocuments.Input input) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Cache-Control", "no-store")
        .body(ApiResponse.ok(documents.create(org, actor, input)));
  }

  @PatchMapping("/{id}")
  public ResponseEntity<ApiResponse<KnowledgeDocuments.Document>> edit(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody Edit edit) {
    return view(
        documents.edit(
            org,
            actor,
            id,
            edit.expectedRevision(),
            new KnowledgeDocuments.Input(edit.title(), edit.format(), edit.content())));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<ApiResponse<KnowledgeDocuments.Document>> archive(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam int expectedRevision) {
    return view(documents.archive(org, actor, id, expectedRevision));
  }

  @PostMapping("/{id}/restore")
  public ResponseEntity<ApiResponse<KnowledgeDocuments.Document>> unarchive(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam int expectedRevision) {
    return view(documents.unarchive(org, actor, id, expectedRevision));
  }

  @ExceptionHandler(KnowledgeDocuments.Conflict.class)
  ResponseEntity<Void> conflict() {
    return ResponseEntity.status(HttpStatus.CONFLICT).header("Cache-Control", "no-store").build();
  }

  @ExceptionHandler(KnowledgeDocuments.Missing.class)
  ResponseEntity<Void> missing() {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).header("Cache-Control", "no-store").build();
  }

  private static <T> ResponseEntity<ApiResponse<T>> view(T data) {
    return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.ok(data));
  }
}
