package com.interview.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 基于 Redis 的滑动窗口 ChatMemory，支持重启恢复。
 *
 * 策略：
 * - 每个 sessionId 对应一个 Redis List，存储最近 maxMessages 条消息（JSON 序列化）
 * - 超出窗口时，将溢出的旧消息用 LLM 压缩为一条摘要 SystemMessage 保留语义
 * - 摘要单独存储在另一个 Redis key，每次 get() 时拼在历史前面
 */
@Slf4j
public class RedisChatMemory implements ChatMemory {

    private static final String MSG_KEY_PREFIX     = "chat:msg:";
    private static final String SUMMARY_KEY_PREFIX = "chat:summary:";

    private final StringRedisTemplate redis;
    private final ChatClient.Builder  chatClientBuilder;
    private final ObjectMapper        objectMapper = new ObjectMapper();
    private final int                 maxMessages;

    public RedisChatMemory(StringRedisTemplate redis, ChatClient.Builder chatClientBuilder, int maxMessages) {
        this.redis             = redis;
        this.chatClientBuilder = chatClientBuilder;
        this.maxMessages       = maxMessages;
    }

    @Override
    public void add(String conversationId, List<Message> messages) {
        String key = MSG_KEY_PREFIX + conversationId;
        for (Message msg : messages) {
            try {
                String json = objectMapper.writeValueAsString(Map.of(
                        "role", roleOf(msg),
                        "text", msg.getText()
                ));
                redis.opsForList().rightPush(key, json);
            } catch (Exception e) {
                log.warn("[RedisChatMemory] 序列化消息失败: {}", e.getMessage());
            }
        }
        compressIfNeeded(conversationId, key);
    }

    @Override
    public List<Message> get(String conversationId) {
        String key = MSG_KEY_PREFIX + conversationId;
        List<String> rawList = redis.opsForList().range(key, 0, -1);
        List<Message> result = new ArrayList<>();

        // 先拼摘要（如果有）
        String summary = redis.opsForValue().get(SUMMARY_KEY_PREFIX + conversationId);
        if (summary != null && !summary.isBlank()) {
            result.add(new SystemMessage("【历史对话摘要】\n" + summary));
        }

        if (rawList != null) {
            for (String raw : rawList) {
                try {
                    Map<String, String> map = objectMapper.readValue(raw, new TypeReference<>() {});
                    result.add(deserialize(map.get("role"), map.get("text")));
                } catch (Exception e) {
                    log.warn("[RedisChatMemory] 反序列化消息失败: {}", e.getMessage());
                }
            }
        }
        return result;
    }

    @Override
    public void clear(String conversationId) {
        redis.delete(MSG_KEY_PREFIX + conversationId);
        redis.delete(SUMMARY_KEY_PREFIX + conversationId);
    }

    // ---- 私有方法 ----

    private void compressIfNeeded(String conversationId, String key) {
        Long size = redis.opsForList().size(key);
        if (size == null || size <= maxMessages) return;

        // 取出溢出的旧消息（超出窗口的部分）
        long overflow = size - maxMessages;
        List<String> oldRaw = redis.opsForList().range(key, 0, overflow - 1);
        if (oldRaw == null || oldRaw.isEmpty()) return;

        // 构建旧消息文本
        StringBuilder sb = new StringBuilder();
        for (String raw : oldRaw) {
            try {
                Map<String, String> map = objectMapper.readValue(raw, new TypeReference<>() {});
                String role = "user".equals(map.get("role")) ? "候选人" : "面试官";
                sb.append(role).append("：").append(map.get("text")).append("\n");
            } catch (Exception ignored) {}
        }

        // LLM 压缩为摘要
        String newSummary = summarize(conversationId, sb.toString());

        // 保存摘要，删除已压缩的旧消息
        redis.opsForValue().set(SUMMARY_KEY_PREFIX + conversationId, newSummary);
        redis.opsForList().trim(key, overflow, -1);

        log.info("[RedisChatMemory] sessionId={} 压缩 {} 条旧消息为摘要", conversationId, overflow);
    }

    private String summarize(String conversationId, String dialogue) {
        // 拼接已有摘要（增量压缩）
        String existing = redis.opsForValue().get(SUMMARY_KEY_PREFIX + conversationId);
        String context = (existing != null && !existing.isBlank())
                ? "已有摘要：\n" + existing + "\n\n新增对话：\n" + dialogue
                : dialogue;

        String prompt = """
                请将以下面试对话压缩为简洁摘要（不超过200字），保留关键技术问答要点，供后续面试轮次参考。
                只输出摘要内容，不要解释。

                %s
                """.formatted(context);

        try {
            String result = chatClientBuilder.build().prompt(prompt).call().content();
            return result != null ? result.trim() : dialogue;
        } catch (Exception e) {
            log.warn("[RedisChatMemory] 摘要压缩失败，保留原文: {}", e.getMessage());
            return dialogue;
        }
    }

    private String roleOf(Message msg) {
        if (msg instanceof UserMessage)      return "user";
        if (msg instanceof AssistantMessage) return "assistant";
        return "system";
    }

    private Message deserialize(String role, String text) {
        return switch (role) {
            case "user"      -> new UserMessage(text);
            case "assistant" -> new AssistantMessage(text);
            default          -> new SystemMessage(text);
        };
    }
}
