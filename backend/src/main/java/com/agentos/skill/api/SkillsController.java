package com.agentos.skill.api;

import com.agentos.auth.HumanIdentity;
import com.agentos.common.api.ApiResponse;
import com.agentos.skill.application.Skills;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "agentos.skills.enabled", havingValue = "true")
@RequestMapping("/api/v1/organizations/{org}/skills")
public class SkillsController {
  public record Create(String name, String instructions) {}

  public record Revise(int expectedRevision, String instructions) {}

  public record Assign(int expectedRevision, int revision) {}

  private final Skills skills;

  public SkillsController(Skills skills) {
    this.skills = skills;
  }

  @GetMapping
  public ResponseEntity<ApiResponse<List<Skills.Summary>>> catalog(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam(required = false) UUID after) {
    return view(skills.catalog(org, actor, after));
  }

  @PostMapping
  public ResponseEntity<ApiResponse<Skills.Summary>> create(
      @PathVariable UUID org,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody Create input) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .cacheControl(CacheControl.noStore())
        .body(ApiResponse.ok(skills.create(org, actor, input.name(), input.instructions())));
  }

  @GetMapping("/{skill}/versions")
  public ResponseEntity<ApiResponse<List<Skills.Version>>> versions(
      @PathVariable UUID org,
      @PathVariable UUID skill,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam(defaultValue = "2147483648") long before) {
    return view(skills.versions(org, actor, skill, before));
  }

  @PostMapping("/{skill}/versions")
  public ResponseEntity<ApiResponse<Skills.Version>> revise(
      @PathVariable UUID org,
      @PathVariable UUID skill,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody Revise input) {
    return view(skills.revise(org, actor, skill, input.expectedRevision(), input.instructions()));
  }

  @GetMapping("/agents/{agent}")
  public ResponseEntity<ApiResponse<List<Skills.Assignment>>> assignments(
      @PathVariable UUID org,
      @PathVariable UUID agent,
      @AuthenticationPrincipal HumanIdentity actor) {
    return view(skills.assignments(org, actor, agent));
  }

  @PutMapping("/agents/{agent}/{skill}")
  public ResponseEntity<Void> assign(
      @PathVariable UUID org,
      @PathVariable UUID agent,
      @PathVariable UUID skill,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestBody Assign input) {
    skills.assign(org, actor, agent, skill, input.expectedRevision(), input.revision());
    return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
  }

  @DeleteMapping("/agents/{agent}/{skill}")
  public ResponseEntity<Void> remove(
      @PathVariable UUID org,
      @PathVariable UUID agent,
      @PathVariable UUID skill,
      @AuthenticationPrincipal HumanIdentity actor,
      @RequestParam int expectedRevision) {
    skills.assign(org, actor, agent, skill, expectedRevision, null);
    return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
  }

  @ExceptionHandler(Skills.Missing.class)
  ResponseEntity<Void> missing() {
    return ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build();
  }

  @ExceptionHandler(Skills.Conflict.class)
  ResponseEntity<Void> conflict() {
    return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore()).build();
  }

  private static <T> ResponseEntity<ApiResponse<T>> view(T data) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(data));
  }
}
