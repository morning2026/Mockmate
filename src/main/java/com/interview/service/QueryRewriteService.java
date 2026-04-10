package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

/**
 * 查询重写：将用户的口语化回答改写为检索友好的技术关键词 query，
 * 再用于向量库召回，提升知识库命中率。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QueryRewriteService {

    private final ChatClient.Builder chatClientBuilder;

    /**
     * 将用户回答改写为适合向量检索的技术 query。
     * 若改写失败或结果为空，回退到原始输入。
     */
    public String rewrite(String userAnswer) {
        String prompt = """
                你是一个信息检索专家。请将下面这段面试回答改写为适合向量数据库检索的技术关键词短语。
                要求：
                - 提取核心技术概念，去掉口语化表达
                - 输出 1 行，不超过 30 个字
                - 只输出改写结果，不要解释

                面试回答：%s
                """.formatted(userAnswer);

        try {
            String rewritten = chatClientBuilder.build().prompt(prompt).call().content();
            if (rewritten != null && !rewritten.isBlank()) {
                log.debug("[查询重写] 原始: {} → 改写: {}", userAnswer, rewritten.trim());
                return rewritten.trim();
            }
        } catch (Exception e) {
            log.warn("[查询重写] 改写失败，回退原始输入: {}", e.getMessage());
        }
        return userAnswer;
    }
}
