package com.agentos.skill.application;

import com.agentos.auth.HumanIdentity;
import com.agentos.auth.OrganizationAdminAccess;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Skills {
  public record Summary(UUID id, String name, int revision) {}

  public record Version(int revision, String instructions) {}

  public record Assignment(UUID skillId, String name, int revision) {}

  public static final class Missing extends RuntimeException {}

  public static final class Conflict extends RuntimeException {}

  private final JdbcTemplate jdbc;

  public Skills(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Summary> catalog(UUID org, HumanIdentity actor, UUID after) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    String sql = "select id,name,revision from workspace_skills where organization_id=?";
    return jdbc.query(
        sql + (after == null ? "" : " and id>?") + " order by id limit 50",
        (rs, row) -> new Summary(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)),
        after == null ? new Object[] {org} : new Object[] {org, after});
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Version> versions(UUID org, HumanIdentity actor, UUID skill, long before) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    var rows =
        jdbc.query(
            "select revision,instructions from workspace_skill_versions where organization_id=?"
                + " and skill_id=? and revision<? order by revision desc limit 20",
            (rs, row) -> new Version(rs.getInt(1), rs.getString(2)),
            org,
            skill,
            before);
    if (rows.isEmpty() && !exists("workspace_skills", org, skill)) throw new Missing();
    return rows;
  }

  @Transactional
  public Summary create(UUID org, HumanIdentity actor, String name, String instructions) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    if (name == null || name.isBlank() || name.length() > 120 || name.indexOf(0) >= 0)
      throw new IllegalArgumentException("Invalid skill name");
    validateInstructions(instructions);
    UUID id = UUID.randomUUID();
    jdbc.update(
        "insert into workspace_skills(organization_id,id,name,revision) values(?,?,?,1)",
        org,
        id,
        name.strip());
    append(org, id, 1, instructions);
    return new Summary(id, name.strip(), 1);
  }

  @Transactional
  public Version revise(
      UUID org, HumanIdentity actor, UUID skill, int expected, String instructions) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    validateInstructions(instructions);
    if (expected < 1 || expected == Integer.MAX_VALUE)
      throw new IllegalArgumentException("Invalid revision");
    if (!exists("workspace_skills", org, skill)) throw new Missing();
    if (jdbc.update(
            "update workspace_skills set revision=revision+1 where organization_id=? and id=? and revision=?",
            org,
            skill,
            expected)
        != 1) throw new Conflict();
    return append(org, skill, expected + 1, instructions);
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Assignment> assignments(UUID org, HumanIdentity actor, UUID agent) {
    OrganizationAdminAccess.require(jdbc, org, actor, false);
    if (!exists("agents", org, agent)) throw new Missing();
    return jdbc.query(
        """
        select a.skill_id,s.name,a.revision from agent_skill_assignments a
        join workspace_skills s on s.organization_id=a.organization_id and s.id=a.skill_id
        where a.organization_id=? and a.agent_id=? order by s.name,a.skill_id
        """,
        (rs, row) -> new Assignment(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3)),
        org,
        agent);
  }

  @Transactional
  public void assign(
      UUID org, HumanIdentity actor, UUID agent, UUID skill, int expected, Integer revision) {
    OrganizationAdminAccess.require(jdbc, org, actor, true);
    if (!exists("agents", org, agent) || !exists("workspace_skills", org, skill))
      throw new Missing();
    var current =
        jdbc
            .queryForList(
                "select revision from agent_skill_assignments where organization_id=? and agent_id=? and skill_id=?",
                Integer.class,
                org,
                agent,
                skill)
            .stream()
            .findFirst()
            .orElse(0);
    if (expected != current) throw new Conflict();
    if (revision == null) {
      jdbc.update(
          "delete from agent_skill_assignments where organization_id=? and agent_id=? and skill_id=?",
          org,
          agent,
          skill);
      return;
    }
    if (jdbc.queryForList(
            "select revision from workspace_skill_versions where organization_id=? and skill_id=? and revision=?",
            Integer.class,
            org,
            skill,
            revision)
        .isEmpty()) throw new Missing();
    if (current == 0) {
      Integer count =
          jdbc.queryForObject(
              "select count(*) from agent_skill_assignments where organization_id=? and agent_id=?",
              Integer.class,
              org,
              agent);
      if (count != null && count >= 50) throw new Conflict();
      jdbc.update(
          "insert into agent_skill_assignments(organization_id,agent_id,skill_id,revision) values(?,?,?,?)",
          org,
          agent,
          skill,
          revision);
    } else if (!current.equals(revision)) {
      jdbc.update(
          "update agent_skill_assignments set revision=? where organization_id=? and agent_id=? and skill_id=?",
          revision,
          org,
          agent,
          skill);
    }
  }

  private boolean exists(String table, UUID org, UUID id) {
    return !jdbc.queryForList(
            "select id from " + table + " where organization_id=? and id=?", UUID.class, org, id)
        .isEmpty();
  }

  private Version append(UUID org, UUID skill, int revision, String instructions) {
    jdbc.update(
        "insert into workspace_skill_versions(organization_id,skill_id,revision,instructions) values(?,?,?,?)",
        org,
        skill,
        revision,
        instructions);
    return new Version(revision, instructions);
  }

  private static void validateInstructions(String instructions) {
    if (instructions == null
        || instructions.isBlank()
        || instructions.length() > 12000
        || instructions.indexOf(0) >= 0) throw new IllegalArgumentException("Invalid instructions");
  }
}
