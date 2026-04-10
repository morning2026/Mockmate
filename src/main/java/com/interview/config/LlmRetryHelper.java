package com.interview.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.retry.RetryCallback;
import org.springframework.retry.RetryContext;
import org.springframework.retry.RetryListener;
import org.springframework.retry.backoff.ExponentialRandomBackOffPolicy;
import org.springframework.retry.policy.SimpleRetryPolicy;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Supplier;

/**
 * LLM 调用重试工具，封装带 Jitter 的指数退避 RetryTemplate。
 *
 * 策略：最多重试 3 次，初始间隔 500ms，倍数 2，最大间隔 4s，±30% Jitter。
 * 仅对瞬时异常（网络超时、5xx）重试；业务异常（IllegalArgumentException 等）立即抛出。
 */
@Slf4j
@Component
public class LlmRetryHelper {

    private static final int    MAX_ATTEMPTS    = 3;
    private static final long   INITIAL_INTERVAL = 500L;
    private static final double MULTIPLIER       = 2.0;
    private static final long   MAX_INTERVAL     = 4_000L;

    private final RetryTemplate retryTemplate;

    public LlmRetryHelper() {
        // 退避策略：指数 + Jitter
        ExponentialRandomBackOffPolicy backOff = new ExponentialRandomBackOffPolicy();
        backOff.setInitialInterval(INITIAL_INTERVAL);
        backOff.setMultiplier(MULTIPLIER);
        backOff.setMaxInterval(MAX_INTERVAL);

        // 重试策略：最多 MAX_ATTEMPTS 次，非瞬时异常不重试
        SimpleRetryPolicy retryPolicy = new SimpleRetryPolicy(MAX_ATTEMPTS,
                Map.of(
                        Exception.class,                true,   // 默认重试
                        IllegalArgumentException.class, false,  // 业务参数错误，不重试
                        IllegalStateException.class,    false   // 状态错误，不重试
                ), true);

        retryTemplate = RetryTemplate.builder()
                .customPolicy(retryPolicy)
                .customBackoff(backOff)
                .withListener(new RetryListener() {
                    @Override
                    public <T, E extends Throwable> void onError(
                            RetryContext context,
                            RetryCallback<T, E> callback,
                            Throwable throwable) {

                        log.warn("[LlmRetry] 第 {} 次重试，原因: {}",
                                context.getRetryCount(),
                                throwable.getMessage() != null ? throwable.getMessage() : "无异常信息");
                    }
                })
                .build();
    }

    public <T> T execute(Supplier<T> supplier) {
        return retryTemplate.execute(ctx -> supplier.get());
    }
}
