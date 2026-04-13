package com.interview.service;

import lombok.RequiredArgsConstructor;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class KnowledgeSearchTool {

    private final QueryRewriteService queryRewriteService;
    private final MemoryService memoryService;

    @Tool(description = "从 Java 八股知识库中检索与 query 相关的知识点，用于技术面试提问。query 应为具体的技术主题，如\"HashMap 底层原理\"、\"JVM 垃圾回收\"。")
    public String searchKnowledge(String query) {
        String rewrittenQuery = queryRewriteService.rewrite(query);
        List<Document> docs = memoryService.hybridSearchKnowledge(rewrittenQuery, 5);
        if (docs.isEmpty()) return "知识库中未找到相关内容。";
        return docs.stream().map(Document::getText).collect(Collectors.joining("\n"));
    }
}
