package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Redis 令牌桶限流，按 sessionId 粒度控制 /interview/chat 请求频率。
 *
 * 策略：每个 sessionId 每分钟最多 10 次请求（令牌桶容量 10，每 6 秒补充 1 个）。
 *       全局每分钟最多 100 次请求（所有 session 共享）。
 * 实现：用 Redis String 存储剩余令牌数，TTL 60s 自动重置。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RateLimiterService {

    private final StringRedisTemplate redisTemplate;

    /** 每个 session 窗口（60s）最多允许的请求数 */
    private static final int MAX_TOKENS = 10;
    /** 全局窗口（60s）最多允许的请求数 */
    private static final int GLOBAL_MAX_TOKENS = 100;
    /** 令牌桶 key 前缀 */
    private static final String KEY_PREFIX = "rate:chat:";
    /** 全局令牌桶 key */
    private static final String GLOBAL_KEY = "rate:chat:global";

    /**
     * 尝试消耗一个全局令牌。
     *
     * @return true 表示允许通过；false 表示触发全局限流
     */
    public boolean tryAcquireGlobal() {
        Long count = redisTemplate.opsForValue().increment(GLOBAL_KEY);
        if (count == null) return true;

        if (count == 1) {
            redisTemplate.expire(GLOBAL_KEY, Duration.ofSeconds(60));
        }

        if (count > GLOBAL_MAX_TOKENS) {
            log.warn("[全局限流] 触发全局限流，当前窗口已请求 {} 次", count);
            return false;
        }
        return true;
    }

    /**
     * 尝试消耗一个 session 令牌。
     *
     * @return true 表示允许通过；false 表示触发限流
     */
    public boolean tryAcquire(String sessionId) {
        String key = KEY_PREFIX + sessionId;

        Long count = redisTemplate.opsForValue().increment(key);
        if (count == null) return true;

        if (count == 1) {
            redisTemplate.expire(key, Duration.ofSeconds(60));
        }

        if (count > MAX_TOKENS) {
            log.warn("[限流] sessionId={} 触发限流，当前窗口已请求 {} 次", sessionId, count);
            return false;
        }
        return true;
    }
}
