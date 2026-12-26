package org.example.harness;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatMemoryCleanupJobTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

    @Test
    void deletesConversationsIdleLongerThanTtl() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(7);
        ChatMemoryCleanupJob job = new ChatMemoryCleanupJob(jdbcTemplate, Duration.ofMinutes(60), CLOCK);

        int deleted = job.deleteStale();

        assertEquals(7, deleted);
        // порог = сейчас - TTL
        verify(jdbcTemplate).update(
                ChatMemoryCleanupJob.DELETE_STALE_SQL,
                Timestamp.from(NOW.minus(Duration.ofMinutes(60))));
    }

    @Test
    void runDoesNotPropagateDatabaseErrors() {
        when(jdbcTemplate.update(anyString(), any(Object[].class)))
                .thenThrow(new IllegalStateException("db is down"));
        ChatMemoryCleanupJob job = new ChatMemoryCleanupJob(jdbcTemplate, Duration.ofMinutes(60), CLOCK);

        assertDoesNotThrow(job::run);
    }

    @Test
    void rejectsNonPositiveTtl() {
        assertThrows(IllegalArgumentException.class,
                () -> new ChatMemoryCleanupJob(jdbcTemplate, Duration.ZERO, CLOCK));
    }
}
