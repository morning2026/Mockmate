package com.interview.controller;

import com.interview.model.MemoryMeta;
import com.interview.service.MemoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/memory")
@RequiredArgsConstructor
public class MemoryController {

    private final MemoryService memoryService;
    private final ChatMemory chatMemory;
    private final ChatClient.Builder chatClientBuilder;

    /**
     * 固化长期记忆
     * POST /memory/long/add
     * body: { "content": "...", "type": "resume", "sessionId": "xxx" }
     */
    @PostMapping("/long/add")
    public Map<String, String> addLong(@RequestBody Map<String, String> body) {
        String id = memoryService.addMemory(
                body.get("content"),
                body.get("type"),
                body.get("sessionId")
        );
        return Map.of("status", "ok", "id", id);
    }

    /**
     * 查看长期记忆列表
     * GET /memory/long/list?sessionId=xxx&type=resume
     */
    @GetMapping("/long/list")
    public List<MemoryMeta> listLong(
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String type) {
        return memoryService.listMemories(sessionId, type);
    }

    /**
     * 按 ID 删除单条长期记忆
     * DELETE /memory/long/{id}
     */
    @DeleteMapping("/long/{id}")
    public Map<String, String> deleteLong(@PathVariable String id) {
        memoryService.deleteMemory(id);
        return Map.of("status", "ok");
    }

    /**
     * 清空长期记忆（sessionId / type 可选过滤）
     * DELETE /memory/long/clear?sessionId=xxx&type=resume
     */
    @DeleteMapping("/long/clear")
    public Map<String, String> clearLong(
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String type) {
        memoryService.clearMemories(sessionId, type);
        return Map.of("status", "ok");
    }

    /**
     * 纠正/更新单条长期记忆（先删后插，重新 embedding）
     * PUT /memory/long/{id}
     * body: { "content": "纠正后的内容", "sessionId": "xxx", "type": "project" }
     */
    @PutMapping("/long/{id}")
    public Map<String, String> updateLong(@PathVariable String id, @RequestBody Map<String, String> body) {
        // 先查出原记忆的 sessionId 和 type（从 memory_meta）
        List<MemoryMeta> list = memoryService.listMemories(null, null);
        MemoryMeta old = list.stream().filter(m -> m.getId().equals(id)).findFirst().orElse(null);
        if (old == null) {
            return Map.of("status", "not_found");
        }
        String sessionId = body.getOrDefault("sessionId", old.getSessionId());
        String type = body.getOrDefault("type", old.getType());
        String content = body.get("content");

        memoryService.deleteMemory(id);
        String newId = memoryService.addMemory(content, type, sessionId);
        return Map.of("status", "ok", "newId", newId);
    }

    /**
     * 写入一条面经（公共数据，按公司关联）
     * 写入前用 LLM 提取技术考点，过滤非技术噪音。
     * POST /memory/experience/add
     * body: { "content": "...", "targetCompany": "字节跳动" }
     */
    @PostMapping("/experience/add")
    public Map<String, String> addExperience(@RequestBody Map<String, String> body) {
        String raw = body.get("content");
        String targetCompany = body.get("targetCompany");
        String cleaned = extractTechPoints(raw);
        log.info("[面经清洗] 原始长度={} 清洗后长度={}", raw.length(), cleaned.length());
        String id = memoryService.addExperienceMemory(cleaned, targetCompany);
        return Map.of("status", "ok", "id", id);
    }

    private String extractTechPoints(String content) {
        String prompt = """
                从以下面经原文中提取技术考点，只保留被问到的技术问题、知识点、手撕题目。
                去掉面试流程、面试官态度、薪资待遇、自我介绍、个人感受等非技术内容。
                直接输出提取结果，每条一行，不加序号和多余说明。

                面经原文：
                %s
                """.formatted(content);
        try {
            String result = chatClientBuilder.build().prompt(prompt).call().content();
            return (result == null || result.isBlank()) ? content : result;
        } catch (Exception e) {
            log.warn("[面经清洗] LLM 调用失败，使用原文: {}", e.getMessage());
            return content;
        }
    }

    /**
     * 检索指定公司面经
     * POST /memory/experience/search
     * body: { "query": "...", "targetCompany": "字节跳动", "topK": "5" }
     */
    @PostMapping("/experience/search")
    public List<String> searchExperience(@RequestBody Map<String, String> body) {
        int topK = Integer.parseInt(body.getOrDefault("topK", "5"));
        return memoryService.searchExperience(body.get("query"), body.get("targetCompany"), topK)
                .stream().map(d -> d.getText()).toList();
    }
}

