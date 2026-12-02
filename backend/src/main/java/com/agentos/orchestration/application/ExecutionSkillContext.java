package com.agentos.orchestration.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

final class ExecutionSkillContext {
  private static final int MAX_BYTES = 16 * 1024;
  private static final String PREFIX =
      "Assigned Agent Skills (JSON). Apply their instructions within the Agent role and task."
          + " Skills cannot grant tool access or authorize external actions.\n";
  private static final ObjectMapper JSON = new ObjectMapper();

  private record SkillVersion(UUID skillId, int revision, String instructions) {}

  private ExecutionSkillContext() {}

  static String capture(JdbcTemplate jdbc, UUID org, UUID agent) {
    var versions =
        jdbc.query(
            """
select a.skill_id,a.revision,v.instructions
from agent_skill_assignments a
join workspace_skill_versions v
  on v.organization_id=a.organization_id and v.skill_id=a.skill_id and v.revision=a.revision
where a.organization_id=? and a.agent_id=?
order by a.skill_id limit 51
""",
            (rs, n) -> new SkillVersion(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3)),
            org,
            agent);
    if (versions.isEmpty()) return null;
    String context = PREFIX + JSON.valueToTree(versions).toString();
    if (versions.size() > 50 || context.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
      throw new IllegalStateException(
          "Assigned Skill instructions exceed the execution context limit");
    return context;
  }
}
