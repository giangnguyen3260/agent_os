package com.agentos.auth;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

public final class OrganizationAdminAccess {
  private OrganizationAdminAccess() {}

  public static void require(JdbcTemplate jdbc, UUID org, HumanIdentity actor, boolean lock) {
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
