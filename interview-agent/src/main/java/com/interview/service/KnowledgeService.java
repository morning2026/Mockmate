package com.interview.service;

import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class KnowledgeService {

    private final VectorStore vectorStore;
    private final ChatClient.Builder chatClientBuilder;

    /**
     * 写入知识库：把一条八股文存入 PGVector
     */
    public void addDocument(String content) {
        Document doc = new Document(content);
        vectorStore.add(List.of(doc));
    }

    /**
     * 批量写入知识库
     */
    public void addDocuments(List<String> contents) {
        List<Document> docs = contents.stream()
                .map(Document::new)
                .collect(Collectors.toList());
        vectorStore.add(docs);
    }

    /**
     * RAG 问答：根据问题召回相关知识，再让 LLM 回答
     */
    public String ask(String question) {
        // 1. 从向量库召回最相关的 5 条（只检索知识库，不混入简历等其他类型）
        List<Document> relatedDocs = vectorStore.similaritySearch(
                SearchRequest.builder()
                        .query(question)
                        .topK(5)
                        .filterExpression("type == 'knowledge'")
                        .build()
        );

        // 2. 拼接上下文
        String context = relatedDocs.stream()
                .map(Document::getText)
                .collect(Collectors.joining("\n\n---\n\n"));

        // 3. 带上下文问 LLM
        String prompt = """
                你是一位 Java 技术面试专家。请根据以下知识库内容回答用户的问题。
                如果知识库中没有相关内容，就直接根据你的知识回答，不要编造。

                知识库内容：
                %s

                用户问题：%s
                """.formatted(context, question);

        return chatClientBuilder.build()
                .prompt(prompt)
                .call()
                .content();
    }
}
