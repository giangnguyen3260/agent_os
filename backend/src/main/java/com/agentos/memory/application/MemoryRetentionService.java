package com.agentos.memory.application;

import com.agentos.auth.HumanIdentity;
import com.agentos.auth.OrganizationAdminAccess;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemoryRetentionService {
  public record Policy(Integer archivedDays, long revision, boolean cleanupEnabled) {}

  public record Update(Integer archivedDays, long expectedRevision) {}

  private static final int MAX_DAYS = 3650;
  private static final int ENTRY_BATCH = 100;
  private final JdbcTemplate jdbc;
  private final NamedParameterJdbcTemplate named;
  private final boolean cleanupEnabled;

  public MemoryRetentionService(
      JdbcTemplate jdbc,
      @Value("${agentos.memory.retention.cleanup-enabled:false}") boolean cleanupEnabled) {
    this.jdbc = jdbc;
    this.named = new NamedParameterJdbcTemplate(jdbc);
    this.cleanupEnabled = cleanupEnabled;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public Policy get(UUID org, HumanIdentity actor) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    return current(org);
  }

  @Transactional
  public Policy update(UUID org, HumanIdentity actor, Update command) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    Integer days = command.archivedDays();
    if (days != null && (days < 1 || days > MAX_DAYS))
      throw new IllegalArgumentException("Archived retention must be between 1 and 3650 days");
    Policy prior = current(org);
    if (prior.revision() != command.expectedRevision()) throw new MemoryService.Conflict();
    if (Objects.equals(prior.archivedDays(), days)) return prior;
    long revision = Math.incrementExact(prior.revision());
    if (prior.revision() == 0) {
      jdbc.update(
          "insert into memory_retention_policies(organization_id,archived_days,revision,updated_by)"
              + " values(?,?,?,?)",
          org,
          days,
          revision,
          actor.id());
    } else {
      jdbc.update(
          "update memory_retention_policies set archived_days=?,revision=?,updated_by=?,"
              + "updated_at=current_timestamp where organization_id=?",
          days,
          revision,
          actor.id(),
          org);
    }
    return new Policy(days, revision, cleanupEnabled);
  }

  private Policy current(UUID org) {
    return jdbc
        .query(
            "select archived_days,revision from memory_retention_policies where organization_id=?",
            (rs, n) -> new Policy(rs.getObject(1, Integer.class), rs.getLong(2), cleanupEnabled),
            org)
        .stream()
        .findFirst()
        .orElseGet(() -> new Policy(null, 0, cleanupEnabled));
  }

  @Transactional(timeout = 10)
  int purgeArchived(UUID org) {
    if (!cleanupEnabled
        || jdbc.queryForList("select id from organizations where id=? for update", UUID.class, org)
            .isEmpty()) return 0;
    Integer days = current(org).archivedDays();
    if (days == null) return 0;
    var now = jdbc.queryForObject("select current_timestamp", OffsetDateTime.class);
    var cutoff =
        Objects.requireNonNull(now)
            .toInstant()
            .minus(days, ChronoUnit.DAYS)
            .atOffset(ZoneOffset.UTC);
    var ids =
        jdbc.queryForList(
            """
select e.id from memory_entries e join memory_entry_versions v
  on (e.organization_id,e.id,e.revision)=(v.organization_id,v.memory_id,v.revision)
where e.organization_id=? and e.archived and v.created_at<=?
order by v.created_at,e.id limit ?
""",
            UUID.class,
            org,
            cutoff,
            ENTRY_BATCH);
    if (ids.isEmpty()) return 0;
    var parameters = Map.of("org", org, "ids", ids);
    named.update(
        "delete from memory_entry_versions where organization_id=:org and memory_id in (:ids)",
        parameters);
    int removed =
        named.update(
            "delete from memory_entries where organization_id=:org and archived and id in (:ids)",
            parameters);
    if (removed != ids.size()) throw new IllegalStateException("Memory cleanup batch changed");
    return removed;
  }
}
