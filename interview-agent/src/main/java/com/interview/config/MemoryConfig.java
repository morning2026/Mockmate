package com.interview.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.client.RestTemplate;

@Configuration
public class MemoryConfig {

    /** 滑动窗口大小：保留最近 10 条消息（5轮问答），超出部分 LLM 压缩为摘要 */
    private static final int MAX_MESSAGES = 10;

    @Bean
    public RestTemplate restTemplate() {
        return new RestTemplate();
    }

    @Bean
    public ChatMemory chatMemory(StringRedisTemplate redisTemplate,
                                 ChatClient.Builder chatClientBuilder,
                                 LlmRetryHelper llmRetryHelper) {
        return new RedisChatMemory(redisTemplate, chatClientBuilder, llmRetryHelper, MAX_MESSAGES);
    }
}

