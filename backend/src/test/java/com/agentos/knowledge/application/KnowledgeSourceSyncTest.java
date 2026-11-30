package com.agentos.knowledge.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.agentos.auth.HumanIdentity;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties =
        "spring.datasource.url=jdbc:h2:mem:knowledge_sync;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;INIT=CREATE"
            + " DOMAIN IF NOT EXISTS TIMESTAMPTZ AS TIMESTAMP WITH TIME ZONE")
@ActiveProfiles("test")
class KnowledgeSourceSyncTest {
  private static final String URL = "https://docs.example.com/guide.md";
  @Autowired JdbcTemplate jdbc;
  @Autowired KnowledgeDocuments documents;
  @Autowired PlatformTransactionManager manager;

  @Test
  void changesCreateOneRevisionAndLocalEditDuringFetchPausesWithoutOverwrite() {
    UUID org = UUID.randomUUID();
    UUID account = UUID.randomUUID();
    var actor = new HumanIdentity(account, account + "@example.test", "Admin");
    jdbc.update(
        "insert into organizations(id,name,slug,status,created_at,updated_at)"
            + " values(?,'Test',?,'ACTIVE',current_timestamp,current_timestamp)",
        org,
        org.toString());
    jdbc.update(
        "insert into human_accounts(id,email,display_name,password_hash) values(?,?,?,'unused')",
        account,
        actor.email(),
        actor.displayName());
    jdbc.update(
        "insert into organization_memberships(account_id,organization_id,role) values(?,?,'ADMIN')",
        account,
        org);
    var document =
        documents.create(
            org,
            actor,
            new KnowledgeDocuments.Input(
                "Keep my title", KnowledgeDocuments.Format.MARKDOWN, "Original"));
    var received = new AtomicReference<>("Updated remotely");
    var onFetch = new AtomicReference<Runnable>(() -> {});
    var imports =
        new KnowledgeUrlImport(
            jdbc,
            URL,
            "",
            uri -> {
              onFetch.get().run();
              return new KnowledgeUrlImport.Source(
                  "text/plain", received.get().getBytes(StandardCharsets.UTF_8));
            });
    var sync = new KnowledgeSourceSync(jdbc, documents, imports, manager, true);
    var tx = new TransactionTemplate(manager);
    tx.execute(status -> sync.configure(org, document.id(), actor, 1, URL));

    sync.sweep();
    var updated = documents.get(org, actor, document.id()).version();
    assertThat(updated.revision()).isEqualTo(2);
    assertThat(updated.title()).isEqualTo("Keep my title");
    assertThat(updated.content()).isEqualTo("Updated remotely");
    due(org);
    sync.sweep();
    assertThat(documents.get(org, actor, document.id()).version().revision()).isEqualTo(2);

    received.set("Concurrent remote result");
    onFetch.set(
        () ->
            documents.edit(
                org,
                actor,
                document.id(),
                2,
                new KnowledgeDocuments.Input(
                    "Keep my title", KnowledgeDocuments.Format.MARKDOWN, "Local edit")));
    due(org);
    sync.sweep();
    assertThat(documents.get(org, actor, document.id()).version().content())
        .isEqualTo("Local edit");
    assertThat(sync.get(org, document.id(), actor).status()).isEqualTo("PAUSED");
    assertThat(
            jdbc.queryForObject(
                "select status from knowledge_source_sync where organization_id=?",
                String.class,
                org))
        .isEqualTo("PAUSED");
    tx.execute(status -> sync.configure(org, document.id(), actor, 3, null));
    assertThat(sync.get(org, document.id(), actor).url()).isNull();
  }

  private void due(UUID org) {
    jdbc.update(
        "update knowledge_source_sync set next_check=? where organization_id=?",
        OffsetDateTime.now().minusMinutes(1),
        org);
  }
}
