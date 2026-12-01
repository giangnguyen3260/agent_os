package com.agentos.memory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.agentos.auth.HumanIdentity;
import com.agentos.knowledge.application.KnowledgeDocuments;
import com.agentos.skill.application.Skills;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
    properties = {
      "agentos.memory.enabled=true",
      "spring.datasource.url=jdbc:h2:mem:memory_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE"
          + " DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE"
    })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(
    properties = {
      "agentos.memory.retention.cleanup-enabled=true",
      "agentos.knowledge.enabled=true",
      "agentos.skills.enabled=true",
      "agentos.memory.retention.delay-ms=3600000"
    })
class MemoryIntegrationTest {
  @Autowired JdbcTemplate jdbc;
  @Autowired MemoryService memory;
  @Autowired KnowledgeDocuments knowledge;
  @Autowired MemoryRetentionService retention;
  @Autowired MemoryRetentionScheduler scheduler;
  @Autowired MockMvc mvc;
  @Autowired Skills skills;

  record Fixture(UUID org, UUID team, HumanIdentity actor) {}

  Fixture fixture() {
    UUID org = UUID.randomUUID(), team = UUID.randomUUID(), id = UUID.randomUUID();
    String email = id + "@example.test";
    jdbc.update(
        "insert into organizations(id,name,slug,status,created_at,updated_at)"
            + " values(?,'Org',?,'ACTIVE',current_timestamp,current_timestamp)",
        org,
        org.toString());
    jdbc.update(
        "insert into teams(id,organization_id,name,status,created_at,updated_at)"
            + " values(?,?,'Team','ACTIVE',current_timestamp,current_timestamp)",
        team,
        org);
    jdbc.update(
        "insert into human_accounts(id,email,display_name,password_hash)"
            + " values(?,?,'Admin','unused')",
        id,
        email);
    jdbc.update(
        "insert into organization_memberships(account_id,organization_id,role) values(?,?,'ADMIN')",
        id,
        org);
    return new Fixture(org, team, new HumanIdentity(id, email, "Admin"));
  }

  @Test
  void skillsPinImmutableVersionsAndRejectStaleOrCrossWorkspaceAssignments() throws Exception {
    var f = fixture();
    var other = fixture();
    UUID agent = UUID.randomUUID();
    jdbc.update(
        "insert into agents(id,organization_id,team_id,name,role,level,status,autonomy_level,created_at,updated_at)"
            + " values(?,?,?,'Reviewer','QA','MID','ACTIVE','SUGGEST',current_timestamp,current_timestamp)",
        agent,
        f.org(),
        f.team());
    var skill = skills.create(f.org(), f.actor(), "Review", "Review v1");
    String path = "/api/v1/organizations/" + f.org() + "/skills/agents/" + agent + "/" + skill.id();
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    String body = "{\"expectedRevision\":0,\"revision\":1}";
    mvc.perform(put(path).with(auth).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    mvc.perform(put(path).with(auth).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isNoContent());
    skills.revise(f.org(), f.actor(), skill.id(), 1, "Review v2");
    assertThat(skills.versions(f.org(), f.actor(), skill.id(), 3))
        .extracting(Skills.Version::instructions)
        .containsExactly("Review v2", "Review v1");
    assertThat(skills.assignments(f.org(), f.actor(), agent))
        .containsExactly(new Skills.Assignment(skill.id(), "Review", 1));
    assertThatThrownBy(() -> skills.assign(f.org(), f.actor(), agent, skill.id(), 0, 2))
        .isInstanceOf(Skills.Conflict.class);
    assertThatThrownBy(() -> skills.assign(other.org(), other.actor(), agent, skill.id(), 0, 2))
        .isInstanceOf(Skills.Missing.class);
    skills.assign(f.org(), f.actor(), agent, skill.id(), 1, 2);
    skills.assign(f.org(), f.actor(), agent, skill.id(), 2, null);
    assertThat(skills.assignments(f.org(), f.actor(), agent)).isEmpty();
  }

  @Test
  void revisionsAndArchivePreserveHistory() {
    var f = fixture();
    var entry =
        memory.create(
            f.org(),
            f.actor(),
            new MemoryService.Create(
                MemoryService.Scope.TEAM, f.team(), null, null, null, "original"));
    assertThat(memory.revise(f.org(), f.actor(), entry.id(), 1, "updated").revision()).isEqualTo(2);
    assertThatThrownBy(() -> memory.revise(f.org(), f.actor(), entry.id(), 1, "stale"))
        .isInstanceOf(MemoryService.Conflict.class);
    assertThat(memory.archive(f.org(), f.actor(), entry.id(), 2).archived()).isTrue();
    assertThat(memory.list(f.org(), f.actor(), null, null)).isEmpty();
    assertThat(memory.history(f.org(), f.actor(), entry.id(), Long.MAX_VALUE))
        .extracting(MemoryService.Version::content)
        .containsExactly("updated", "updated", "original");
  }

  @Test
  void scopeConstraintsAndFreshMembershipPreventCrossTenantAccess() {
    var one = fixture();
    var two = fixture();
    assertThatThrownBy(
            () ->
                memory.create(
                    one.org(),
                    one.actor(),
                    new MemoryService.Create(
                        MemoryService.Scope.TEAM, two.team(), null, null, null, "foreign")))
        .isInstanceOf(IllegalArgumentException.class);
    var entry =
        memory.create(
            two.org(),
            two.actor(),
            new MemoryService.Create(
                MemoryService.Scope.TEAM, two.team(), null, null, null, "private"));
    assertThatThrownBy(() -> memory.get(one.org(), one.actor(), entry.id()))
        .isInstanceOf(MemoryService.Missing.class);
    assertThatThrownBy(() -> memory.get(two.org(), one.actor(), entry.id()))
        .isInstanceOf(AccessDeniedException.class);
    jdbc.update(
        "update organization_memberships set role='MEMBER' where organization_id=?", two.org());
    assertThatThrownBy(() -> memory.get(two.org(), two.actor(), entry.id()))
        .isInstanceOf(AccessDeniedException.class);
  }

  @Test
  void archivedRetentionUsesArchiveAgeAndExplicitOrganizationPolicy() {
    var f = fixture();
    var other = fixture();
    var archived =
        new MemoryService.Create(
            MemoryService.Scope.ORGANIZATION, null, null, null, null, "reference");
    var expired = memory.create(f.org(), f.actor(), archived);
    var current = memory.create(f.org(), f.actor(), archived);
    var active = memory.create(f.org(), f.actor(), archived);
    var foreign = memory.create(other.org(), other.actor(), archived);
    memory.revise(f.org(), f.actor(), expired.id(), 1, "second");
    memory.archive(f.org(), f.actor(), expired.id(), 2);
    memory.archive(f.org(), f.actor(), current.id(), 1);
    memory.archive(other.org(), other.actor(), foreign.id(), 1);
    var old = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).minusDays(45);
    for (UUID memoryId : List.of(expired.id(), active.id(), foreign.id())) {
      jdbc.update("update memory_entry_versions set created_at=? where memory_id=?", old, memoryId);
    }
    // Age of a prior version never determines eligibility.
    jdbc.update(
        "update memory_entry_versions set created_at=? where memory_id=? and revision=1",
        old,
        current.id());

    assertThat(retention.get(f.org(), f.actor()).archivedDays()).isNull();
    assertThat(retention.purgeArchived(f.org())).isZero();
    assertThat(
            retention
                .update(f.org(), f.actor(), new MemoryRetentionService.Update(60, 0))
                .revision())
        .isEqualTo(1);
    assertThat(retention.purgeArchived(f.org())).isZero();
    assertThatThrownBy(
            () -> retention.update(f.org(), f.actor(), new MemoryRetentionService.Update(1, 0)))
        .isInstanceOf(MemoryService.Conflict.class);
    assertThatThrownBy(() -> retention.get(f.org(), other.actor()))
        .isInstanceOf(AccessDeniedException.class);

    retention.update(f.org(), f.actor(), new MemoryRetentionService.Update(30, 1));
    scheduler.sweep();
    assertThatThrownBy(() -> memory.get(f.org(), f.actor(), expired.id()))
        .isInstanceOf(MemoryService.Missing.class);
    assertThat(
            jdbc.queryForObject(
                "select count(*) from memory_entry_versions where memory_id=?",
                Integer.class,
                expired.id()))
        .isZero();
    assertThat(memory.get(f.org(), f.actor(), current.id()).archived()).isTrue();
    assertThat(memory.get(f.org(), f.actor(), active.id()).archived()).isFalse();
    assertThat(memory.get(other.org(), other.actor(), foreign.id()).archived()).isTrue();
    assertThat(retention.purgeArchived(f.org())).isZero();

    assertThat(
            retention
                .update(f.org(), f.actor(), new MemoryRetentionService.Update(null, 2))
                .revision())
        .isEqualTo(3);
    assertThat(retention.get(f.org(), f.actor()).archivedDays()).isNull();
  }

  @Test
  void retentionHttpRequiresCsrfAndRejectsAmbiguousNumbers() throws Exception {
    var f = fixture();
    String path = "/api/v1/organizations/" + f.org() + "/memory/retention";
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    String body = "{\"archivedDays\":30,\"expectedRevision\":0}";
    mvc.perform(get(path).with(auth))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.data.revision").value(0));
    mvc.perform(patch(path).with(auth).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    mvc.perform(
            patch(path)
                .with(auth)
                .with(csrf())
                .contentType("application/json")
                .content(body.replace("30", "1.2")))
        .andExpect(status().isBadRequest());
    mvc.perform(
            patch(path)
                .with(auth)
                .with(csrf())
                .contentType("application/json")
                .content(body.replace("30", "30,\"archivedDays\":1")))
        .andExpect(status().isBadRequest());
    mvc.perform(patch(path).with(auth).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.archivedDays").value(30))
        .andExpect(jsonPath("$.data.revision").value(1));
    mvc.perform(patch(path).with(auth).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isConflict());
  }

  @Test
  void knowledgeTitlesSearchLiterallyAndDocumentsKeepTenantBoundHistory() {
    var org = fixture();
    var other = fixture();
    var format = KnowledgeDocuments.Format.MARKDOWN;
    var draft = new KnowledgeDocuments.Input("  Cẩm nang 100%  ", format, "# Introduction");
    var source = knowledge.create(org.org(), org.actor(), draft);
    knowledge.create(
        org.org(), org.actor(), new KnowledgeDocuments.Input("Cẩm nang 1000", format, "Other"));
    knowledge.create(other.org(), other.actor(), draft);
    assertThat(knowledge.list(org.org(), org.actor(), "100%", false, false, null))
        .extracting(KnowledgeDocuments.Summary::title)
        .containsExactly("Cẩm nang 100%");
    assertThat(knowledge.list(org.org(), org.actor(), "100%", false, false, source.id())).isEmpty();
    assertThatThrownBy(() -> knowledge.get(other.org(), other.actor(), source.id()))
        .isInstanceOf(KnowledgeDocuments.Missing.class);
    assertThatThrownBy(() -> knowledge.get(org.org(), other.actor(), source.id()))
        .isInstanceOf(AccessDeniedException.class);
    var correction =
        new KnowledgeDocuments.Input("Cẩm nang", format, "**New** <script>ignored</script>");
    assertThat(
            knowledge.edit(org.org(), org.actor(), source.id(), 1, correction).version().revision())
        .isEqualTo(2);
    assertThatThrownBy(() -> knowledge.edit(org.org(), org.actor(), source.id(), 1, draft))
        .isInstanceOf(KnowledgeDocuments.Conflict.class);
    assertThat(knowledge.archive(org.org(), org.actor(), source.id(), 2).archived()).isTrue();
    assertThat(knowledge.list(org.org(), org.actor(), null, false, true, null))
        .extracting(KnowledgeDocuments.Summary::id)
        .containsExactly(source.id());
    assertThat(knowledge.history(org.org(), org.actor(), source.id(), 3L))
        .extracting(KnowledgeDocuments.Version::content)
        .containsExactly(correction.content(), draft.content());
  }

  @Test
  void downloadReturnsTheExactRevisionAndHonorsWorkspaceAuthority() throws Exception {
    var f = fixture();
    var other = fixture();
    String original = "# Hướng dẫn\n<b>Nội dung gốc</b>\n";
    var document =
        knowledge.create(
            f.org(),
            f.actor(),
            new KnowledgeDocuments.Input(
                "Vietnamese guide", KnowledgeDocuments.Format.MARKDOWN, original));
    knowledge.edit(
        f.org(),
        f.actor(),
        document.id(),
        1,
        new KnowledgeDocuments.Input("Replacement", KnowledgeDocuments.Format.TEXT, "New body"));
    knowledge.archive(f.org(), f.actor(), document.id(), 2);
    String route = "/knowledge/documents/" + document.id() + "/versions/";
    String base = "/api/v1/organizations/" + f.org() + route;
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    var response =
        mvc.perform(get(base + "1/download").with(auth))
            .andExpect(status().isOk())
            .andExpect(header().string("Content-Type", "text/plain;charset=UTF-8"))
            .andExpect(
                header()
                    .string(
                        "Content-Disposition",
                        "attachment; filename=\"knowledge-" + document.id() + "-v1.md\""))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("X-Content-Type-Options", "nosniff"))
            .andReturn()
            .getResponse();
    assertThat(response.getContentAsByteArray())
        .isEqualTo(original.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    mvc.perform(get(base + "4/download").with(auth)).andExpect(status().isNotFound());
    var otherAuth =
        authentication(new UsernamePasswordAuthenticationToken(other.actor(), null, List.of()));
    mvc.perform(get("/api/v1/organizations/" + other.org() + route + "1/download").with(otherAuth))
        .andExpect(status().isNotFound());
    jdbc.update(
        "update organization_memberships set role='MEMBER' where organization_id=?", f.org());
    mvc.perform(get(base + "1/download").with(auth)).andExpect(status().isForbidden());
  }

  @Test
  void restoringArchivedKnowledgeChecksRevisionAndAppendsHistory() throws Exception {
    var f = fixture();
    var input = new KnowledgeDocuments.Input("Guide", KnowledgeDocuments.Format.TEXT, "Original");
    var document = knowledge.create(f.org(), f.actor(), input);
    knowledge.archive(f.org(), f.actor(), document.id(), 1);
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    String path =
        "/api/v1/organizations/" + f.org() + "/knowledge/documents/" + document.id() + "/restore";
    mvc.perform(post(path).param("expectedRevision", "2").with(auth))
        .andExpect(status().isForbidden());
    mvc.perform(post(path).param("expectedRevision", "1").with(auth).with(csrf()))
        .andExpect(status().isConflict());
    mvc.perform(post(path).param("expectedRevision", "2").with(auth).with(csrf()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.archived").value(false))
        .andExpect(jsonPath("$.data.version.revision").value(3))
        .andExpect(jsonPath("$.data.version.content").value("Original"));
    assertThatThrownBy(() -> knowledge.unarchive(f.org(), f.actor(), document.id(), 3))
        .isInstanceOf(KnowledgeDocuments.Conflict.class);
    assertThat(knowledge.history(f.org(), f.actor(), document.id(), null))
        .extracting(KnowledgeDocuments.Version::revision)
        .containsExactly(3, 2, 1);
  }

  @Test
  void contentSearchUsesOnlyCurrentAuthorizedVersionsAndReturnsSummaries() throws Exception {
    var f = fixture();
    var other = fixture();
    var format = KnowledgeDocuments.Format.TEXT;
    var input = new KnowledgeDocuments.Input("Operations", format, "Keep 100%_of the result");
    var first = knowledge.create(f.org(), f.actor(), input);
    var archived = knowledge.create(f.org(), f.actor(), input);
    knowledge.archive(f.org(), f.actor(), archived.id(), 1);
    knowledge.create(other.org(), other.actor(), input);
    knowledge.create(
        f.org(),
        f.actor(),
        new KnowledgeDocuments.Input("Different", format, "Keep 100%Xof the result"));
    String query = "100%_OF";
    assertThat(knowledge.list(f.org(), f.actor(), query, false, false, null)).isEmpty();
    assertThat(knowledge.list(f.org(), f.actor(), query, true, false, null))
        .extracting(KnowledgeDocuments.Summary::id)
        .containsExactly(first.id());
    assertThat(knowledge.list(f.org(), f.actor(), query, true, false, first.id())).isEmpty();
    assertThat(knowledge.list(f.org(), f.actor(), query, true, true, null))
        .extracting(KnowledgeDocuments.Summary::id)
        .containsExactly(archived.id());

    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    mvc.perform(
            get("/api/v1/organizations/" + f.org() + "/knowledge/documents")
                .param("query", query)
                .param("includeContent", "true")
                .with(auth))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].title").value("Operations"))
        .andExpect(jsonPath("$.data[0].content").doesNotExist());

    knowledge.edit(
        f.org(),
        f.actor(),
        first.id(),
        1,
        new KnowledgeDocuments.Input("Operations", format, "Revised"));
    assertThat(knowledge.list(f.org(), f.actor(), query, true, false, null)).isEmpty();
  }

  @Test
  void knowledgeApiRequiresCsrfAndDoesNotCacheContent() throws Exception {
    var f = fixture();
    String path = "/api/v1/organizations/" + f.org() + "/knowledge/documents";
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    String body = "{\"title\":\"Reference\",\"format\":\"TEXT\",\"content\":\"Private material\"}";
    mvc.perform(post(path).with(auth).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    mvc.perform(post(path).with(auth).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isCreated())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.data.version.content").value("Private material"));
    mvc.perform(get(path).with(auth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].content").doesNotExist());
    jdbc.update(
        "update organization_memberships set role='MEMBER' where organization_id=?", f.org());
    mvc.perform(get(path).with(auth)).andExpect(status().isForbidden());
  }

  @Test
  void repositoryCatalogDefaultsEmptyAndRequiresCurrentAdmin() throws Exception {
    var f = fixture();
    String path = "/api/v1/organizations/" + f.org() + "/knowledge/documents/repository-files";
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    mvc.perform(get(path).with(auth))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.data").isEmpty());
    jdbc.update(
        "update organization_memberships set role='MEMBER' where organization_id=?", f.org());
    mvc.perform(get(path).with(auth)).andExpect(status().isForbidden());
  }

  @Test
  void knowledgeUrlPreviewRequiresCsrfAndDisablesUnconfiguredFetches() throws Exception {
    var f = fixture();
    String path = "/api/v1/organizations/" + f.org() + "/knowledge/documents/url-preview";
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    String body = "{\"url\":\"https://docs.example.com/guide.md\"}";
    mvc.perform(post(path).with(auth).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    mvc.perform(post(path).with(auth).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Cache-Control", "no-store"));
    assertThat(knowledge.list(f.org(), f.actor(), null, false, false, null)).isEmpty();
  }

  @Test
  void httpWriteRequiresCsrfAndResponseIsNotCacheable() throws Exception {
    var f = fixture();
    String path = "/api/v1/organizations/" + f.org() + "/memory";
    var auth = authentication(new UsernamePasswordAuthenticationToken(f.actor(), null, List.of()));
    String body = "{\"scope\":\"ORGANIZATION\",\"content\":\"example\"}";
    mvc.perform(post(path).with(auth).contentType("application/json").content(body))
        .andExpect(status().isForbidden());
    mvc.perform(post(path).with(auth).with(csrf()).contentType("application/json").content(body))
        .andExpect(status().isCreated())
        .andExpect(header().string("Cache-Control", "no-store"));
    mvc.perform(get(path).with(auth))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "no-store"));
  }
}
