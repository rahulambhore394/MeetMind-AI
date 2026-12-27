package com.meetmind.meetmind_backend.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * Sliding-window rate limiter backed by Redis, so every instance of the service shares one view
 * of a client's request count.
 *
 * <p>The window is evaluated inside a single Lua script. Doing it in several round trips
 * ({@code ZREMRANGEBYSCORE}, {@code ZCARD}, {@code ZADD}) left a gap where concurrent requests all
 * read the same count and were all admitted — a burst of N requests could exceed the limit by N.
 *
 * <p>What happens when Redis is unavailable is a deployment decision, not a detail:
 * {@code ratelimit.fail-open=true} keeps the API usable (development, single-node deployments),
 * while {@code false} keeps brute-force protection in place and answers 429 instead. The
 * production profile defaults to failing closed.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    /**
     * KEYS[1] = bucket, ARGV[1] = now (epoch seconds), ARGV[2] = window seconds,
     * ARGV[3] = limit, ARGV[4] = unique member. Returns 1 when admitted, 0 when throttled.
     */
    private static final RedisScript<Long> WINDOW_SCRIPT = new DefaultRedisScript<>("""
            local key = KEYS[1]
            local now = tonumber(ARGV[1])
            local window = tonumber(ARGV[2])
            local limit = tonumber(ARGV[3])
            local member = ARGV[4]
            redis.call('ZREMRANGEBYSCORE', key, 0, now - window)
            local count = redis.call('ZCARD', key)
            if count >= limit then
                return 0
            end
            redis.call('ZADD', key, now, member)
            redis.call('PEXPIRE', key, window * 2000)
            return 1
            """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final boolean failOpen;
    private volatile long lastWarnMs = 0L;

    public RateLimiterService(StringRedisTemplate redisTemplate,
                              @Value("${ratelimit.fail-open:true}") boolean failOpen) {
        this.redisTemplate = redisTemplate;
        this.failOpen = failOpen;
    }

    public boolean isAllowed(String limitKey, String operation, int maxRequests, int windowSeconds) {
        String key = "ratelimit:" + limitKey + ":" + operation;
        try {
            long nowEpoch = Instant.now().getEpochSecond();
            String member = nowEpoch + ":" + System.nanoTime();
            Long admitted = redisTemplate.execute(
                    WINDOW_SCRIPT,
                    List.of(key),
                    String.valueOf(nowEpoch),
                    String.valueOf(windowSeconds),
                    String.valueOf(maxRequests),
                    member);
            return admitted == null || admitted == 1L;
        } catch (Exception e) {
            long now = System.currentTimeMillis();
            if (now - lastWarnMs > 60000L) {
                lastWarnMs = now;
                log.warn("Rate limiter cannot reach Redis ({}). {} further warnings suppressed for 60s.",
                        e.getMessage(), failOpen ? "Failing open" : "Failing closed (429)");
            } else {
                log.debug("Rate limiter Redis error: {}", e.getMessage());
            }
            return failOpen;
        }
    }

    /** Exposed for diagnostics: the window length a throttled client has to wait for. */
    public static String retryAfterSeconds(int windowSeconds) {
        return String.valueOf(Math.max(1, windowSeconds));
    }
}