package com.interview.controller;

import com.interview.service.DataInitService;
import com.interview.service.KnowledgeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/knowledge")
@RequiredArgsConstructor
public class KnowledgeController {

    private final KnowledgeService knowledgeService;
    private final DataInitService dataInitService;

    /**
     * 写入单条知识
     * POST /knowledge/add
     * body: { "content": "HashMap 是线程不安全的，..." }
     */
    @PostMapping("/add")
    public Map<String, String> add(@RequestBody Map<String, String> body) {
        knowledgeService.addDocument(body.get("content"));
        return Map.of("status", "ok");
    }

    /**
     * 批量写入知识
     * POST /knowledge/add-batch
     * body: { "contents": ["...", "..."] }
     */
    @PostMapping("/add-batch")
    public Map<String, String> addBatch(@RequestBody Map<String, List<String>> body) {
        knowledgeService.addDocuments(body.get("contents"));
        return Map.of("status", "ok", "count", String.valueOf(body.get("contents").size()));
    }

    /**
     * RAG 问答
     * POST /knowledge/ask
     * body: { "question": "HashMap 和 ConcurrentHashMap 的区别？" }
     */
    @PostMapping("/ask")
    public Map<String, String> ask(@RequestBody Map<String, String> body) {
        String answer = knowledgeService.ask(body.get("question"));
        return Map.of("answer", answer);
    }

    /**
     * 从 knowledge.txt 批量导入八股数据到向量库
     * POST /knowledge/init
     */
    @PostMapping("/init")
    public Map<String, String> init() {
        try {
            int count = dataInitService.loadFromFile();
            return Map.of("status", "ok", "count", String.valueOf(count));
        } catch (Exception e) {
            return Map.of("status", "error", "message", e.getMessage());
        }
    }
}
