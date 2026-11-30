package com.agentos.knowledge.application;

import com.agentos.auth.HumanIdentity;
import com.agentos.auth.OrganizationAdminAccess;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class KnowledgeSourceSync {
  public record Settings(boolean enabled, String url, String status) {}

  private record Binding(
      UUID org,
      UUID document,
      UUID generation,
      String url,
      UUID actor,
      long credentialVersion,
      int revision,
      String status,
      OffsetDateTime nextCheck) {
    HumanIdentity authorizer() {
      return new HumanIdentity(actor, "", "", credentialVersion);
    }
  }

  private static final Logger LOG = LoggerFactory.getLogger(KnowledgeSourceSync.class);
  private static final String COLUMNS =
      "organization_id,document_id,generation,source_url,actor_id,actor_credential_version,"
          + "document_revision,status,next_check";
  private final JdbcTemplate jdbc;
  private final KnowledgeDocuments documents;
  private final KnowledgeUrlImport imports;
  private final TransactionTemplate transaction;
  private final boolean enabled;

  public KnowledgeSourceSync(
      JdbcTemplate jdbc,
      KnowledgeDocuments documents,
      KnowledgeUrlImport imports,
      PlatformTransactionManager manager,
      @Value("${agentos.knowledge.sync.enabled:false}") boolean enabled) {
    this.jdbc = jdbc;
    this.documents = documents;
    this.imports = imports;
    this.transaction = new TransactionTemplate(manager);
    this.transaction.setTimeout(10);
    this.enabled = enabled;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Settings get(UUID org, UUID document, HumanIdentity actor) {
    var current = documents.get(org, actor, document);
    var binding = binding(org, document);
    if (binding == null) return new Settings(enabled, null, null);
    return new Settings(
        enabled,
        binding.url(),
        current.archived() || current.version().revision() != binding.revision()
            ? "PAUSED"
            : binding.status());
  }

  @Transactional
  public Settings configure(
      UUID org, UUID document, HumanIdentity actor, int expected, String url) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    var current = documents.get(org, actor, document);
    if (current.version().revision() != expected) throw new KnowledgeDocuments.Conflict();
    if (url != null) {
      if (!enabled) throw new KnowledgeUrlImport.Disabled();
      if (current.archived()) throw new KnowledgeDocuments.Conflict();
      url = imports.approvedUri(url).toASCIIString();
    }
    jdbc.update(
        "delete from knowledge_source_sync where organization_id=? and document_id=?",
        org,
        document);
    if (url == null) return new Settings(enabled, null, null);
    jdbc.update(
        "insert into knowledge_source_sync("
            + COLUMNS
            + ") values(?,?,?,?,?,?,?,'ACTIVE',current_timestamp)",
        org,
        document,
        UUID.randomUUID(),
        url,
        actor.id(),
        actor.credentialVersion(),
        expected);
    return new Settings(true, url, "ACTIVE");
  }

  @Scheduled(
      fixedDelayString = "${agentos.knowledge.sync.delay-ms:60000}",
      initialDelayString = "${agentos.knowledge.sync.delay-ms:60000}")
  public void sweep() {
    if (!enabled) return;
    var due =
        jdbc.query(
            "select "
                + COLUMNS
                + " from knowledge_source_sync"
                + " where status in ('ACTIVE','ERROR') and next_check<=current_timestamp"
                + " order by next_check,organization_id,document_id limit 4",
            (rs, row) -> read(rs));
    for (var candidate : due) {
      try {
        refresh(candidate);
      } catch (RuntimeException failure) {
        LOG.warn("Knowledge synchronization failed ({})", failure.getClass().getSimpleName());
      }
    }
  }

  private void refresh(Binding candidate) {
    KnowledgeDocuments.Input input = null;
    String status = "ACTIVE";
    try {
      var document = documents.get(candidate.org(), candidate.authorizer(), candidate.document());
      if (document.archived() || document.version().revision() != candidate.revision()) {
        status = "PAUSED";
      } else {
        input = imports.preview(candidate.org(), candidate.authorizer(), candidate.url());
      }
    } catch (AccessDeniedException
        | IllegalArgumentException
        | KnowledgeUrlImport.Disabled denied) {
      status = "PAUSED";
    } catch (KnowledgeUrlImport.Unavailable unavailable) {
      status = "ERROR";
    }
    var fetched = input;
    String outcome = status;
    transaction.executeWithoutResult(tx -> complete(candidate, fetched, outcome));
  }

  private void complete(Binding candidate, KnowledgeDocuments.Input input, String status) {
    // Serialize with human edits, archive, configuration and other workers.
    jdbc.queryForList(
        "select id from organizations where id=? for update", UUID.class, candidate.org());
    if (!candidate.equals(binding(candidate.org(), candidate.document()))) return;
    int revision = candidate.revision();
    if (!"PAUSED".equals(status)) {
      try {
        OrganizationAdminAccess.require(jdbc, candidate.org(), candidate.authorizer(), true);
        var current = documents.get(candidate.org(), candidate.authorizer(), candidate.document());
        var version = current.version();
        if (current.archived() || version.revision() != revision || revision == Integer.MAX_VALUE) {
          status = "PAUSED";
        } else if (input != null
            && (!input.content().equals(version.content()) || input.format() != version.format())) {
          var saved =
              documents.edit(
                  candidate.org(),
                  candidate.authorizer(),
                  candidate.document(),
                  revision,
                  new KnowledgeDocuments.Input(version.title(), input.format(), input.content()));
          revision = saved.version().revision();
        }
      } catch (AccessDeniedException denied) {
        status = "PAUSED";
      }
    }
    var now = jdbc.queryForObject("select current_timestamp", OffsetDateTime.class);
    jdbc.update(
        "update knowledge_source_sync set status=?,document_revision=?,next_check=?"
            + " where organization_id=? and document_id=?",
        status,
        revision,
        now.plusMinutes(15),
        candidate.org(),
        candidate.document());
  }

  private Binding binding(UUID org, UUID document) {
    return jdbc
        .query(
            "select "
                + COLUMNS
                + " from knowledge_source_sync where organization_id=? and document_id=?",
            (rs, row) -> read(rs),
            org,
            document)
        .stream()
        .findFirst()
        .orElse(null);
  }

  private static Binding read(ResultSet rs) throws SQLException {
    return new Binding(
        rs.getObject(1, UUID.class),
        rs.getObject(2, UUID.class),
        rs.getObject(3, UUID.class),
        rs.getString(4),
        rs.getObject(5, UUID.class),
        rs.getLong(6),
        rs.getInt(7),
        rs.getString(8),
        rs.getObject(9, OffsetDateTime.class));
  }
}
