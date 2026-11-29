package com.agentos.knowledge.api;

import com.agentos.auth.HumanIdentity;
import com.agentos.common.api.ApiResponse;
import com.agentos.knowledge.application.KnowledgeDocuments;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

  private final KnowledgeDocuments documents;

  public KnowledgeController(KnowledgeDocuments documents) {
    this.documents = documents;
  }

  @GetMapping
  public ResponseEntity<ApiResponse<List<KnowledgeDocuments.Summary>>> list(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam(required = false) String query,
      @RequestParam(defaultValue = "false") boolean archived,
      @RequestParam(required = false) UUID after) {
    return view(documents.list(org, actor, query, archived, after));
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
