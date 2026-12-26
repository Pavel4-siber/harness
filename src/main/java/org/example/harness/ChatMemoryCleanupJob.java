package org.example.harness;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;

/**
 * Периодически удаляет из таблицы истории чата (SPRING_AI_CHAT_MEMORY) диалоги,
 * в которых давно не было новых сообщений.
 * <p>
 * Caffeine в ChatService чистит историю только для диалогов, которые есть в кэше.
 * После перезапуска кэш пуст, и старые диалоги из базы иначе остались бы навсегда.
 * <p>
 * Диалог считается устаревшим, если время ПОСЛЕДНЕГО сообщения в нём старше
 * {@code app.chat.conversation-ttl} (то же значение, что и для кэша).
 * <p>
 * Настройки (все необязательны):
 * <ul>
 *   <li>{@code app.chat.cleanup.enabled} — включить задание (по умолчанию true)</li>
 *   <li>{@code app.chat.cleanup.interval} — пауза между запусками, ISO-8601 (по умолчанию PT10M)</li>
 *   <li>{@code app.chat.cleanup.initial-delay} — задержка перед первым запуском (по умолчанию PT1M)</li>
 * </ul>
 * SQL рассчитан на PostgreSQL (имя таблицы и колонок в нижнем регистре, колонка "timestamp").
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "app.chat.cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class ChatMemoryCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ChatMemoryCleanupJob.class);

    static final String DELETE_STALE_SQL = """
            DELETE FROM spring_ai_chat_memory
            WHERE conversation_id IN (
                SELECT conversation_id
                FROM spring_ai_chat_memory
                GROUP BY conversation_id
                HAVING MAX("timestamp") < ?
            )
            """;

    private final JdbcTemplate jdbcTemplate;
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public ChatMemoryCleanupJob(JdbcTemplate jdbcTemplate,
                                @Value("${app.chat.conversation-ttl:PT60M}") Duration ttl) {
        this(jdbcTemplate, ttl, Clock.systemDefaultZone());
    }

    // Для тестов: подмена часов
    ChatMemoryCleanupJob(JdbcTemplate jdbcTemplate, Duration ttl, Clock clock) {
        if (ttl.isNegative() || ttl.isZero()) {
            throw new IllegalArgumentException("app.chat.conversation-ttl must be positive");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.ttl = ttl;
        this.clock = clock;
    }

    @Scheduled(
            initialDelayString = "${app.chat.cleanup.initial-delay:PT1M}",
            fixedDelayString = "${app.chat.cleanup.interval:PT10M}")
    public void run() {
        try {
            int deleted = deleteStale();
            log.info("Chat memory cleanup: removed {} message(s) from conversations idle for more than {}",
                    deleted, ttl);
        } catch (RuntimeException e) {
            // Не даём задаче падать: в следующий запуск попробуем снова
            log.warn("Chat memory cleanup failed", e);
        }
    }

    /** Удаляет сообщения устаревших диалогов и возвращает число удалённых строк. */
    int deleteStale() {
        Timestamp cutoff = Timestamp.from(clock.instant().minus(ttl));
        return jdbcTemplate.update(DELETE_STALE_SQL, cutoff);
    }
}
