package com.agentos.memory.application;

import com.agentos.auth.HumanIdentity;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemoryService {
  public enum Scope {
    ORGANIZATION,
    TEAM,
    MISSION,
    TASK,
    AGENT
  }

  public record Create(
      Scope scope, UUID teamId, UUID missionId, UUID taskId, UUID agentId, String content) {}

  public record Entry(
      UUID id,
      Scope scope,
      UUID teamId,
      UUID missionId,
      UUID taskId,
      UUID agentId,
      long revision,
      boolean archived,
      String content) {}

  public record Version(long revision, String content, UUID actorId) {}

  public static final class Conflict extends RuntimeException {}

  public static final class Missing extends RuntimeException {}

  private static final String CURRENT =
      """
select e.id,e.scope,e.team_id,e.mission_id,e.task_id,e.agent_id,e.revision,e.archived,v.content
from memory_entries e join memory_entry_versions v
  on (e.organization_id,e.id,e.revision)=(v.organization_id,v.memory_id,v.revision)
where e.organization_id=?
""";
  private final JdbcTemplate jdbc;

  public MemoryService(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Entry> list(UUID org, HumanIdentity actor, Scope scope, UUID after) {
    admin(org, actor, false);
    String scopeFilter = scope == null ? "" : " and e.scope=?";
    String cursor = after == null ? "" : " and e.id>?";
    var args = new java.util.ArrayList<Object>();
    args.add(org);
    if (scope != null) args.add(scope.name());
    if (after != null) args.add(after);
    return entries(
        CURRENT + " and not e.archived" + scopeFilter + cursor + " order by e.id limit 50",
        args.toArray());
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Entry get(UUID org, HumanIdentity actor, UUID id) {
    admin(org, actor, false);
    return current(org, id);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Version> history(UUID org, HumanIdentity actor, UUID id, long before) {
    admin(org, actor, false);
    current(org, id);
    return jdbc.query(
        """
        select revision,content,actor_id from memory_entry_versions
        where organization_id=? and memory_id=? and revision<?
        order by revision desc limit 50
        """,
        (rs, n) -> new Version(rs.getLong(1), rs.getString(2), rs.getObject(3, UUID.class)),
        org,
        id,
        before);
  }

  @Transactional
  public Entry create(UUID org, HumanIdentity actor, Create command) {
    admin(org, actor, true);
    if (command == null || command.scope() == null)
      throw new IllegalArgumentException("Memory scope is required");
    String content = content(command.content());
    UUID id = UUID.randomUUID();
    try {
      jdbc.update(
          """
insert into memory_entries(organization_id,id,scope,team_id,mission_id,task_id,agent_id,revision)
values(?,?,?,?,?,?,?,1)
""",
          org,
          id,
          command.scope().name(),
          command.teamId(),
          command.missionId(),
          command.taskId(),
          command.agentId());
    } catch (DataIntegrityViolationException error) {
      throw new IllegalArgumentException("Invalid memory scope");
    }
    append(org, id, 1, content, actor);
    return current(org, id);
  }

  @Transactional
  public Entry revise(UUID org, HumanIdentity actor, UUID id, long expected, String value) {
    admin(org, actor, true);
    String content = content(value);
    advance(org, id, expected, false);
    append(org, id, expected + 1, content, actor);
    return current(org, id);
  }

  @Transactional
  public Entry archive(UUID org, HumanIdentity actor, UUID id, long expected) {
    admin(org, actor, true);
    Entry previous = current(org, id);
    advance(org, id, expected, true);
    append(org, id, expected + 1, previous.content(), actor);
    return current(org, id);
  }

  private void advance(UUID org, UUID id, long expected, boolean archived) {
    if (expected <= 0 || expected == Long.MAX_VALUE)
      throw new IllegalArgumentException("Invalid revision");
    if (jdbc.update(
            """
            update memory_entries set revision=revision+1,archived=?
            where organization_id=? and id=? and revision=? and not archived
            """,
            archived,
            org,
            id,
            expected)
        != 1) throw new Conflict();
  }

  private void append(UUID org, UUID id, long revision, String value, HumanIdentity actor) {
    jdbc.update(
        """
        insert into memory_entry_versions(organization_id,memory_id,revision,content,actor_id)
        values(?,?,?,?,?)
        """,
        org,
        id,
        revision,
        value,
        actor.id());
  }

  private Entry current(UUID org, UUID id) {
    return entries(CURRENT + " and e.id=?", org, id).stream().findFirst().orElseThrow(Missing::new);
  }

  private List<Entry> entries(String sql, Object... args) {
    return jdbc.query(
        sql,
        (rs, n) ->
            new Entry(
                rs.getObject(1, UUID.class),
                Scope.valueOf(rs.getString(2)),
                rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class),
                rs.getObject(5, UUID.class),
                rs.getObject(6, UUID.class),
                rs.getLong(7),
                rs.getBoolean(8),
                rs.getString(9)),
        args);
  }

  private String content(String value) {
    if (value == null || value.isBlank() || value.length() > 8000 || value.indexOf(0) >= 0)
      throw new IllegalArgumentException("Invalid memory content");
    return value;
  }

  private void admin(UUID org, HumanIdentity actor, boolean lock) {
    String suffix = lock ? " for update" : "";
    if (actor == null
        || jdbc.query(
                "select id from organizations where id=?" + suffix,
                (rs, n) -> rs.getObject(1, UUID.class),
                org)
            .isEmpty()
        || jdbc.query(
                "select id from human_accounts where id=? and enabled=true and credential_version=?"
                    + suffix,
                (rs, n) -> rs.getObject(1, UUID.class),
                actor.id(),
                actor.credentialVersion())
            .isEmpty()
        || jdbc.query(
                "select role from organization_memberships where organization_id=? and account_id=?"
                    + " and role='ADMIN'"
                    + suffix,
                (rs, n) -> rs.getString(1),
                org,
                actor.id())
            .isEmpty()) {
      throw new AccessDeniedException("Request denied");
    }
  }
}
