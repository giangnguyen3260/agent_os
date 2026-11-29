package com.agentos.knowledge.application;

import com.agentos.auth.HumanIdentity;
import com.agentos.auth.OrganizationAdminAccess;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeMissionAssignments {
  public record Target(UUID teamId, UUID missionId) {}

  public record Assignment(UUID teamId, UUID missionId, String missionTitle) {}

  private static final int MISSION_LIMIT = 8;
  private static final int DOCUMENT_LIMIT = 50;
  private final JdbcTemplate jdbc;

  public KnowledgeMissionAssignments(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<Assignment> list(UUID org, HumanIdentity admin, UUID document) {
    OrganizationAdminAccess.require(jdbc, org, admin, false);
    return read(org, document, null);
  }

  @Transactional
  public List<Assignment> attach(UUID org, HumanIdentity admin, UUID document, Target target) {
    OrganizationAdminAccess.require(jdbc, org, admin, true);
    validate(target);
    var assignments = read(org, document, false);
    if (assignments.stream()
        .anyMatch(
            a -> a.teamId().equals(target.teamId()) && a.missionId().equals(target.missionId())))
      return assignments;
    if (jdbc.queryForList(
            "select id from missions where organization_id=? and team_id=? and id=?",
            UUID.class,
            org,
            target.teamId(),
            target.missionId())
        .isEmpty()) throw new KnowledgeDocuments.Missing();
    int attached =
        jdbc.queryForObject(
            "select count(*) from mission_knowledge_documents where organization_id=? and team_id=?"
                + " and mission_id=?",
            Integer.class,
            org,
            target.teamId(),
            target.missionId());
    if (attached >= MISSION_LIMIT || assignments.size() >= DOCUMENT_LIMIT)
      throw new KnowledgeDocuments.Conflict();
    jdbc.update(
        "insert into mission_knowledge_documents(organization_id,team_id,mission_id,document_id)"
            + " values(?,?,?,?)",
        org,
        target.teamId(),
        target.missionId(),
        document);
    return read(org, document, null);
  }

  @Transactional
  public List<Assignment> detach(UUID org, HumanIdentity admin, UUID document, Target target) {
    OrganizationAdminAccess.require(jdbc, org, admin, true);
    validate(target);
    read(org, document, null);
    jdbc.update(
        "delete from mission_knowledge_documents where organization_id=? and team_id=? and"
            + " mission_id=? and document_id=?",
        org,
        target.teamId(),
        target.missionId(),
        document);
    return read(org, document, null);
  }

  private List<Assignment> read(UUID org, UUID document, Boolean archived) {
    var state =
        jdbc.queryForList(
            "select archived from knowledge_documents where organization_id=? and id=?",
            Boolean.class,
            org,
            document);
    if (state.isEmpty()) throw new KnowledgeDocuments.Missing();
    if (archived != null && !state.getFirst().equals(archived))
      throw new KnowledgeDocuments.Conflict();
    return jdbc.query(
        """
select a.team_id,a.mission_id,m.title from mission_knowledge_documents a join missions m
  on (a.organization_id,a.team_id,a.mission_id)=(m.organization_id,m.team_id,m.id)
where a.organization_id=? and a.document_id=? order by m.title,a.mission_id
""",
        (rs, n) ->
            new Assignment(
                rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)),
        org,
        document);
  }

  private static void validate(Target target) {
    if (target == null || target.teamId() == null || target.missionId() == null)
      throw new IllegalArgumentException("Team and Mission are required");
  }
}
