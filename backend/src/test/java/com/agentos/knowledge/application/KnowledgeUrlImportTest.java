package com.agentos.knowledge.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.agentos.auth.HumanIdentity;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;

class KnowledgeUrlImportTest {
  private static final String SOURCE = "https://docs.example.com/guide.md";
  private final HumanIdentity admin =
      new HumanIdentity(UUID.randomUUID(), "admin@example.test", "Admin");
  private final UUID org = UUID.randomUUID();
  private boolean authorized = true;
  private final JdbcTemplate jdbc =
      new JdbcTemplate() {
        @Override
        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
          return authorized ? Collections.singletonList(null) : List.of();
        }
      };

  @Test
  void exactSourceIsFetchedAndUnsafeOrUnconfiguredUrlsNeverReachTransport() {
    var count = new AtomicInteger();
    var service =
        new KnowledgeUrlImport(
            jdbc,
            SOURCE,
            "",
            uri -> {
              assertThat(uri).isEqualTo(URI.create(SOURCE));
              count.incrementAndGet();
              return new KnowledgeUrlImport.Source(
                  "text/plain; charset=utf-8", "# Hướng dẫn".getBytes(StandardCharsets.UTF_8));
            });
    for (String candidate :
        List.of(
            "https://docs.example.com/other.md",
            SOURCE + "?key=abc",
            SOURCE + "#chapter",
            "http://docs.example.com/guide.md",
            "https://docs.example.com:444/guide.md",
            "https://user@docs.example.com/guide.md",
            "https://docs.example.com/a/../guide.md")) {
      assertThatThrownBy(() -> service.preview(org, admin, candidate))
          .isInstanceOf(IllegalArgumentException.class);
    }
    assertThat(count.get()).isZero();
    assertThat(service.preview(org, admin, SOURCE))
        .isEqualTo(
            new KnowledgeDocuments.Input(
                "guide", KnowledgeDocuments.Format.MARKDOWN, "# Hướng dẫn"));
    assertThat(count.get()).isEqualTo(1);
  }

  @Test
  void malformedUtf8AndRevokedAdminCannotReceiveContent() {
    var invalid =
        new KnowledgeUrlImport(
            jdbc,
            SOURCE,
            "",
            uri -> new KnowledgeUrlImport.Source("text/plain", new byte[] {(byte) 0xff}));
    assertThatThrownBy(() -> invalid.preview(org, admin, SOURCE))
        .isInstanceOf(KnowledgeUrlImport.Unavailable.class);
    var revoked =
        new KnowledgeUrlImport(
            jdbc,
            SOURCE,
            "",
            uri -> {
              authorized = false;
              return new KnowledgeUrlImport.Source("text/plain", new byte[] {'x'});
            });
    assertThatThrownBy(() -> revoked.preview(org, admin, SOURCE))
        .isInstanceOf(AccessDeniedException.class);
  }

  @Test
  void catalogListsOnlyExplicitlyPublishedCommitPinnedFilesWithoutFetching() {
    String root = "https://raw.githubusercontent.com/example/manual/" + "a".repeat(40) + "/";
    String guide = root + "docs/Guide.md";
    String rules = root + "Rules.txt";
    String allowed = SOURCE + "," + guide + "," + rules;
    var service =
        new KnowledgeUrlImport(
            jdbc,
            allowed,
            rules + "," + guide,
            uri -> {
              throw new AssertionError("Catalog must not fetch source files");
            });
    assertThat(service.repositoryFiles(org, admin))
        .extracting(KnowledgeUrlImport.RepositoryFile::path)
        .containsExactly("Rules.txt", "docs/Guide.md");
    assertThat(service.repositoryFiles(org, admin))
        .extracting(KnowledgeUrlImport.RepositoryFile::repository)
        .containsOnly("example/manual");
    assertThat(new KnowledgeUrlImport(jdbc, allowed, "", uri -> null).repositoryFiles(org, admin))
        .isEmpty();
    assertThatThrownBy(
            () -> new KnowledgeUrlImport(jdbc, allowed, root + "unapproved.md", uri -> null))
        .isInstanceOf(IllegalArgumentException.class);
    String mutable = "https://raw.githubusercontent.com/example/manual/main/Guide.md";
    assertThatThrownBy(() -> new KnowledgeUrlImport(jdbc, mutable, mutable, uri -> null))
        .isInstanceOf(IllegalArgumentException.class);
    authorized = false;
    assertThatThrownBy(() -> service.repositoryFiles(org, admin))
        .isInstanceOf(AccessDeniedException.class);
  }

  @Test
  void streamingBodyCancelsWhenLengthExceedsLimit() {
    var cancelled = new AtomicBoolean();
    var subscriber = new KnowledgeUrlImport.BoundedBody();
    subscriber.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long count) {}

          @Override
          public void cancel() {
            cancelled.set(true);
          }
        });
    subscriber.onNext(List.of(ByteBuffer.allocate(KnowledgeUrlImport.MAX_BYTES)));
    assertThat(cancelled.get()).isFalse();
    subscriber.onNext(List.of(ByteBuffer.allocate(1)));
    assertThat(cancelled.get()).isTrue();
    assertThatThrownBy(() -> subscriber.getBody().toCompletableFuture().join())
        .isInstanceOf(CompletionException.class)
        .hasCauseInstanceOf(KnowledgeUrlImport.Unavailable.class);
  }
}
