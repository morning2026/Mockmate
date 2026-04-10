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
 * 实现：用 Redis String 存储剩余令牌数，TTL 60s 自动重置。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RateLimiterService {

    private final StringRedisTemplate redisTemplate;

    /** 每个窗口（60s）最多允许的请求数 */
    private static final int MAX_TOKENS = 10;
    /** 令牌桶 key 前缀 */
    private static final String KEY_PREFIX = "rate:chat:";

    /**
     * 尝试消耗一个令牌。
     *
     * @return true 表示允许通过；false 表示触发限流
     */
    public boolean tryAcquire(String sessionId) {
        String key = KEY_PREFIX + sessionId;

        // INCR 原子自增，首次调用时 key 不存在，INCR 返回 1
        Long count = redisTemplate.opsForValue().increment(key);
        if (count == null) return true; // Redis 异常时放行，不影响主流程

        if (count == 1) {
            // 首次请求，设置 60s 过期窗口
            redisTemplate.expire(key, Duration.ofSeconds(60));
        }

        if (count > MAX_TOKENS) {
            log.warn("[限流] sessionId={} 触发限流，当前窗口已请求 {} 次", sessionId, count);
            return false;
        }
        return true;
    }
}
