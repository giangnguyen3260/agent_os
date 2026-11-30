package com.agentos.knowledge.application;

import com.agentos.auth.HumanIdentity;
import com.agentos.auth.OrganizationAdminAccess;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeDocuments {
  public enum Format {
    TEXT,
    MARKDOWN
  }

  public record Input(String title, Format format, String content) {}

  public record Summary(UUID id, int revision, boolean archived, String title, Format format) {}

  public record Version(
      int revision,
      String title,
      Format format,
      String content,
      UUID actorId,
      OffsetDateTime createdAt) {
    @Override
    public String toString() {
      return "KnowledgeVersion[redacted]";
    }
  }

  public record Document(UUID id, boolean archived, Version version) {}

  public static final class Conflict extends RuntimeException {}

  public static final class Missing extends RuntimeException {}

  private static final String CURRENT =
      """
from knowledge_documents d join knowledge_document_versions v
  on (d.organization_id,d.id,d.revision)=(v.organization_id,v.document_id,v.revision)
where d.organization_id=?
""";
  private static final String VERSION_FIELDS =
      "v.revision,v.title,v.format,v.content,v.actor_id,v.created_at";
  private final JdbcTemplate jdbc;

  public KnowledgeDocuments(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Summary> list(
      UUID org,
      HumanIdentity actor,
      String query,
      boolean includeContent,
      boolean archived,
      UUID after) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    String search = query == null ? "" : query.strip();
    if (search.length() > 200 || search.indexOf(0) >= 0)
      throw new IllegalArgumentException("Invalid document search");
    var args = new java.util.ArrayList<Object>(List.of(org, archived));
    String condition = "";
    if (!search.isEmpty()) {
      condition =
          includeContent
              ? """
                 and (position(lower(?) in lower(v.title)) > 0
                      or position(lower(?) in lower(v.content)) > 0)
                """
              : " and position(lower(?) in lower(v.title)) > 0";
      args.add(search);
      if (includeContent) args.add(search);
    }
    if (after != null) {
      condition += " and d.id>?";
      args.add(after);
    }
    return jdbc.query(
        "select d.id,d.revision,d.archived,v.title,v.format "
            + CURRENT
            + " and d.archived=?"
            + condition
            + " order by d.id limit 50",
        (rs, n) ->
            new Summary(
                rs.getObject(1, UUID.class),
                rs.getInt(2),
                rs.getBoolean(3),
                rs.getString(4),
                Format.valueOf(rs.getString(5))),
        args.toArray());
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Document get(UUID org, HumanIdentity actor, UUID id) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    return current(org, id);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Version revision(UUID org, HumanIdentity actor, UUID id, int revision) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    if (revision < 1) throw new IllegalArgumentException("Invalid revision");
    return jdbc
        .query(
            "select "
                + VERSION_FIELDS
                + " from knowledge_document_versions v"
                + " where v.organization_id=? and v.document_id=? and v.revision=?",
            (rs, n) -> version(rs, 1),
            org,
            id,
            revision)
        .stream()
        .findFirst()
        .orElseThrow(Missing::new);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Version> history(UUID org, HumanIdentity actor, UUID id, Long before) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    if (before != null && before < 1) throw new IllegalArgumentException("Invalid revision cursor");
    current(org, id);
    return jdbc.query(
        "select "
            + VERSION_FIELDS
            + " from knowledge_document_versions v"
            + " where v.organization_id=? and v.document_id=? and v.revision<?"
            + " order by v.revision desc limit 10",
        (rs, n) -> version(rs, 1),
        org,
        id,
        before == null ? Long.MAX_VALUE : before);
  }

  @Transactional
  public Document create(UUID org, HumanIdentity actor, Input input) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    var data = validate(input);
    UUID id = UUID.randomUUID();
    jdbc.update(
        "insert into knowledge_documents(organization_id,id,revision) values(?,?,1)", org, id);
    insertVersion(org, id, 1, actor.id(), data);
    return current(org, id);
  }

  @Transactional
  public Document edit(UUID org, HumanIdentity actor, UUID id, int expected, Input input) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    var data = validate(input);
    advance(org, id, expected, false, false);
    insertVersion(org, id, expected + 1, actor.id(), data);
    return current(org, id);
  }

  @Transactional
  public Document archive(UUID org, HumanIdentity actor, UUID id, int expected) {
    return changeArchiveStatus(org, actor, id, expected, true);
  }

  @Transactional
  public Document unarchive(UUID org, HumanIdentity actor, UUID id, int expected) {
    return changeArchiveStatus(org, actor, id, expected, false);
  }

  private Document changeArchiveStatus(
      UUID org, HumanIdentity actor, UUID id, int expected, boolean archived) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    var prior = current(org, id).version();
    advance(org, id, expected, !archived, archived);
    insertVersion(
        org,
        id,
        expected + 1,
        actor.id(),
        new Input(prior.title(), prior.format(), prior.content()));
    return current(org, id);
  }

  private void advance(UUID org, UUID id, int expected, boolean wasArchived, boolean archive) {
    if (expected < 1 || expected == Integer.MAX_VALUE)
      throw new IllegalArgumentException("Invalid revision");
    if (jdbc.update(
            "update knowledge_documents set revision=revision+1,archived=?"
                + " where organization_id=? and id=? and revision=? and archived=?",
            archive,
            org,
            id,
            expected,
            wasArchived)
        != 1) throw new Conflict();
  }

  private Document current(UUID org, UUID id) {
    return jdbc
        .query(
            "select d.id,d.archived," + VERSION_FIELDS + " " + CURRENT + " and d.id=?",
            (rs, n) -> new Document(rs.getObject(1, UUID.class), rs.getBoolean(2), version(rs, 3)),
            org,
            id)
        .stream()
        .findFirst()
        .orElseThrow(Missing::new);
  }

  private static Version version(java.sql.ResultSet rs, int start) throws java.sql.SQLException {
    return new Version(
        rs.getInt(start),
        rs.getString(start + 1),
        Format.valueOf(rs.getString(start + 2)),
        rs.getString(start + 3),
        rs.getObject(start + 4, UUID.class),
        rs.getObject(start + 5, OffsetDateTime.class));
  }

  private void insertVersion(UUID org, UUID id, int revision, UUID actor, Input input) {
    jdbc.update(
        "insert into"
            + " knowledge_document_versions(organization_id,document_id,revision,title,format,content,actor_id)"
            + " values(?,?,?,?,?,?,?)",
        org,
        id,
        revision,
        input.title(),
        input.format().name(),
        input.content(),
        actor);
  }

  private static Input validate(Input input) {
    if (input == null || input.title() == null || input.format() == null || input.content() == null)
      throw new IllegalArgumentException("Title, format and content are required");
    String title = input.title().strip();
    String content = input.content();
    if (title.isBlank()
        || title.length() > 200
        || title.chars().anyMatch(Character::isISOControl)
        || content.isBlank()
        || content.length() > 32000
        || content.indexOf(0) >= 0
        || !StandardCharsets.UTF_8.newEncoder().canEncode(title)
        || !StandardCharsets.UTF_8.newEncoder().canEncode(content))
      throw new IllegalArgumentException("Invalid document title or content");
    return new Input(title, input.format(), content);
  }
}
