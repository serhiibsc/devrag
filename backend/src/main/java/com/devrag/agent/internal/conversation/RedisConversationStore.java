package com.devrag.agent.internal.conversation;

import com.devrag.agent.ConversationSummary;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Durable conversation metadata on {@code cloud}, so the sidebar survives Cloud Run scale-to-zero
 * the same way the chat-memory window does (ADR-016). Two key families per conversation:
 *
 * <ul>
 *   <li>{@code devrag:conv:meta:{conversationId}} — a hash of {@code browserId}, {@code title},
 *       {@code createdAt}, {@code updatedAt}.
 *   <li>{@code devrag:conv:idx:{browserId}} — a sorted set of conversation ids scored by last
 *       activity (so {@code list} is a single {@code ZREVRANGE}, newest first).
 * </ul>
 *
 * <p>Both expire on the same idle TTL as the chat-memory window ({@code app.chat.memory.ttl}),
 * refreshed on each turn, so metadata and messages age out together. Uses the autoconfigured Spring
 * Data {@link StringRedisTemplate} (a framework bean — Modulith-clean from this module), pointed at
 * the same {@code spring.data.redis.*} endpoint as the chat-memory Jedis client. Every method is
 * fail-soft: on a Redis error the sidebar silently degrades rather than failing the request.
 */
@Slf4j
@Component
@Profile("cloud")
class RedisConversationStore implements ConversationStore {

    private static final String META_PREFIX = "devrag:conv:meta:";
    private static final String IDX_PREFIX = "devrag:conv:idx:";
    private static final String F_BROWSER = "browserId";
    private static final String F_TITLE = "title";
    private static final String F_CREATED = "createdAt";
    private static final String F_UPDATED = "updatedAt";

    private final StringRedisTemplate redis;
    private final HashOperations<String, String, String> hash;
    private final Duration ttl;

    RedisConversationStore(
            StringRedisTemplate redis, @Value("${app.chat.memory.ttl:PT24H}") Duration ttl) {
        this.redis = redis;
        this.hash = redis.opsForHash();
        this.ttl = ttl;
    }

    @Override
    public boolean upsert(String browserId, String conversationId) {
        String metaKey = META_PREFIX + conversationId;
        try {
            long now = System.currentTimeMillis();
            boolean isNew = !Boolean.TRUE.equals(redis.hasKey(metaKey));
            if (isNew) {
                hash.put(metaKey, F_BROWSER, browserId);
                hash.put(metaKey, F_CREATED, Long.toString(now));
            }
            hash.put(metaKey, F_UPDATED, Long.toString(now));
            redis.opsForZSet().add(IDX_PREFIX + browserId, conversationId, now);
            redis.expire(metaKey, ttl);
            redis.expire(IDX_PREFIX + browserId, ttl);
            return isNew;
        } catch (RuntimeException e) {
            log.warn("conv-store upsert failed conv={} err={}", conversationId, e.getMessage());
            return false;
        }
    }

    @Override
    public void setTitleIfAbsent(String conversationId, String title) {
        try {
            hash.putIfAbsent(META_PREFIX + conversationId, F_TITLE, title);
        } catch (RuntimeException e) {
            log.warn("conv-store setTitle failed conv={} err={}", conversationId, e.getMessage());
        }
    }

    @Override
    public List<ConversationSummary> list(String browserId) {
        String idxKey = IDX_PREFIX + browserId;
        try {
            Set<String> ids = redis.opsForZSet().reverseRange(idxKey, 0, -1);
            if (ids == null || ids.isEmpty()) {
                return List.of();
            }
            List<ConversationSummary> out = new ArrayList<>(ids.size());
            for (String id : ids) {
                Map<String, String> meta = hash.entries(META_PREFIX + id);
                if (meta.isEmpty()) {
                    // Meta expired but the index member lingered — prune it lazily.
                    redis.opsForZSet().remove(idxKey, id);
                    continue;
                }
                if (!browserId.equals(meta.get(F_BROWSER))) {
                    continue;
                }
                out.add(
                        new ConversationSummary(
                                id, meta.get(F_TITLE), parseLong(meta.get(F_UPDATED))));
            }
            return out;
        } catch (RuntimeException e) {
            log.warn("conv-store list failed browser={} err={}", browserId, e.getMessage());
            return List.of();
        }
    }

    @Override
    public boolean owns(String browserId, String conversationId) {
        try {
            return browserId.equals(hash.get(META_PREFIX + conversationId, F_BROWSER));
        } catch (RuntimeException e) {
            log.warn("conv-store owns failed conv={} err={}", conversationId, e.getMessage());
            return false;
        }
    }

    @Override
    public boolean delete(String browserId, String conversationId) {
        try {
            if (!owns(browserId, conversationId)) {
                return false;
            }
            redis.delete(META_PREFIX + conversationId);
            redis.opsForZSet().remove(IDX_PREFIX + browserId, conversationId);
            return true;
        } catch (RuntimeException e) {
            log.warn("conv-store delete failed conv={} err={}", conversationId, e.getMessage());
            return false;
        }
    }

    private static long parseLong(@Nullable String value) {
        try {
            return value == null ? 0L : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
