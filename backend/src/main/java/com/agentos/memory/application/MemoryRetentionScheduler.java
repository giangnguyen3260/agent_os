package com.agentos.memory.application;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "agentos.memory.retention.cleanup-enabled", havingValue = "true")
class MemoryRetentionScheduler {
  private static final Logger LOG = LoggerFactory.getLogger(MemoryRetentionScheduler.class);
  private static final int BATCH_SIZE = 25;
  private static final String ENABLED =
      "select organization_id from memory_retention_policies where archived_days is not null";

  private final JdbcTemplate jdbc;
  private final MemoryRetentionService retention;
  private UUID cursor;

  MemoryRetentionScheduler(JdbcTemplate jdbc, MemoryRetentionService retention) {
    this.jdbc = jdbc;
    this.retention = retention;
  }

  @Scheduled(
      fixedDelayString = "${agentos.memory.retention.delay-ms:60000}",
      initialDelayString = "${agentos.memory.retention.delay-ms:60000}")
  synchronized void sweep() {
    var organizations =
        cursor == null
            ? jdbc.queryForList(
                ENABLED + " order by organization_id limit ?", UUID.class, BATCH_SIZE)
            : jdbc.queryForList(
                ENABLED + " and organization_id>? order by organization_id limit ?",
                UUID.class,
                cursor,
                BATCH_SIZE);
    for (UUID organization : organizations) {
      try {
        int removed = retention.purgeArchived(organization);
        if (removed > 0) LOG.info("Removed {} expired archived Memory entries", removed);
      } catch (RuntimeException failure) {
        LOG.warn(
            "Memory retention batch failed ({}); will retry on a later scan",
            failure.getClass().getSimpleName());
      }
    }
    cursor = organizations.size() == BATCH_SIZE ? organizations.getLast() : null;
  }
}
