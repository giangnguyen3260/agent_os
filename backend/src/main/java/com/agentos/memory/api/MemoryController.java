package com.agentos.memory.api;

import com.agentos.auth.HumanIdentity;
import com.agentos.common.api.ApiResponse;
import com.agentos.memory.application.MemoryRetentionService;
import com.agentos.memory.application.MemoryService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "agentos.memory.enabled", havingValue = "true")
@RequestMapping("/api/v1/organizations/{org}/memory")
public class MemoryController {
  public record Revision(long expectedRevision, String content) {}

  private static final ObjectReader RETENTION_JSON =
      new ObjectMapper()
          .readerFor(JsonNode.class)
          .with(
              DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
              DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  private final MemoryService service;
  private final MemoryRetentionService retention;

  public MemoryController(MemoryService service, MemoryRetentionService retention) {
    this.service = service;
    this.retention = retention;
  }

  @GetMapping("/retention")
  public ResponseEntity<ApiResponse<MemoryRetentionService.Policy>> retention(
      @PathVariable UUID org, @AuthenticationPrincipal HumanIdentity actor) {
    return view(retention.get(org, actor));
  }

  @PatchMapping(path = "/retention", consumes = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ApiResponse<MemoryRetentionService.Policy>> updateRetention(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody byte[] payload) {
    if (payload.length > 256) throw new IllegalArgumentException("Invalid retention policy");
    JsonNode body;
    try {
      body = RETENTION_JSON.readValue(payload);
    } catch (IOException invalid) {
      throw new IllegalArgumentException("Invalid retention policy");
    }
    if (body == null) throw new IllegalArgumentException("Invalid retention policy");
    JsonNode days = body.path("archivedDays");
    JsonNode revision = body.path("expectedRevision");
    if (!body.isObject()
        || body.size() != 2
        || !(days.isNull() || days.isIntegralNumber() && days.canConvertToInt())
        || !revision.isIntegralNumber()
        || !revision.canConvertToLong()
        || revision.longValue() < 0) throw new IllegalArgumentException("Invalid retention policy");
    return view(
        retention.update(
            org,
            actor,
            new MemoryRetentionService.Update(
                days.isNull() ? null : days.intValue(), revision.longValue())));
  }

  @GetMapping
  public ResponseEntity<ApiResponse<List<MemoryService.Entry>>> list(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam(required = false) MemoryService.Scope scope,
      @RequestParam(required = false) UUID after) {
    return view(service.list(org, actor, scope, after));
  }

  @GetMapping("/{id}")
  public ResponseEntity<ApiResponse<MemoryService.Entry>> get(
      @PathVariable UUID org, @PathVariable UUID id, @AuthenticationPrincipal HumanIdentity actor) {
    return view(service.get(org, actor, id));
  }

  @GetMapping("/{id}/versions")
  public ResponseEntity<ApiResponse<List<MemoryService.Version>>> history(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam(defaultValue = "9223372036854775807") long before) {
    return view(service.history(org, actor, id, before));
  }

  @PostMapping
  public ResponseEntity<ApiResponse<MemoryService.Entry>> create(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody MemoryService.Create body) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Cache-Control", "no-store")
        .body(ApiResponse.ok(service.create(org, actor, body)));
  }

  @PatchMapping("/{id}")
  public ResponseEntity<ApiResponse<MemoryService.Entry>> revise(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody Revision body) {
    return view(service.revise(org, actor, id, body.expectedRevision(), body.content()));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<ApiResponse<MemoryService.Entry>> archive(
      @PathVariable UUID org,
      @PathVariable UUID id,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam long expectedRevision) {
    return view(service.archive(org, actor, id, expectedRevision));
  }

  private <T> ResponseEntity<ApiResponse<T>> view(T data) {
    return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.ok(data));
  }

  @ExceptionHandler(MemoryService.Conflict.class)
  public ResponseEntity<Void> conflict() {
    return ResponseEntity.status(HttpStatus.CONFLICT).header("Cache-Control", "no-store").build();
  }

  @ExceptionHandler(MemoryService.Missing.class)
  public ResponseEntity<Void> missing() {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).header("Cache-Control", "no-store").build();
  }
}
