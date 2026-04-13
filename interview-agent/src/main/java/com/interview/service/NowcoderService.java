package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class NowcoderService {

    private final MemoryService memoryService;
    private final RestTemplate restTemplate;
    private final ChatClient.Builder chatClientBuilder;

    private static final String API_URL =
            "https://m.nowcoder.com/mianshitop/questions?page={page}&size={size}&sortBy=examCount&sortOrder=desc";
    private static final int PAGE_SIZE = 20;

    /**
     * 一次性拉取指定公司的所有面经，写入向量库。
     * overwrite=true 时先清空该公司旧数据再写入。
     *
     * @return 实际写入条数
     */
    public int fetchAndStore(String targetCompany, boolean overwrite) {
        if (overwrite) {
            memoryService.clearExperience(targetCompany);
        }

        int page = 1;
        int total = Integer.MAX_VALUE;
        int stored = 0;

        while ((page - 1) * PAGE_SIZE < total) {
            Map<String, Object> resp = fetchPage(page);
            if (resp == null) break;

            total = (int) resp.get("total");
            List<Map<String, Object>> items = (List<Map<String, Object>>) resp.get("data");
            if (items == null || items.isEmpty()) break;

            for (Map<String, Object> item : items) {
                String companyName = (String) item.getOrDefault("companyName", "");
                String knowledge = (String) item.getOrDefault("knowledge", "");
                // 公司名包含匹配（companyName 可能是逗号分隔的多公司）
                if (!containsCompany(companyName, targetCompany)) continue;
                if (!isRelevant(knowledge)) continue;

                String title = (String) item.getOrDefault("title", "");

                if (title.isBlank()) continue;

                String content = knowledge.isBlank() ? title : "[" + knowledge + "] " + title;
                memoryService.addExperienceMemory(content, targetCompany);
                stored++;
            }

            log.info("[牛客拉取] company={} page={} total={} 本页匹配={}", targetCompany, page, total, stored);
            page++;
        }

        log.info("[牛客拉取完成] company={} 共写入 {} 条", targetCompany, stored);
        return stored;
    }

    private static final List<String> EXCLUDE_KEYWORDS = List.of(
            "前端", "C++", "测试", "Vue", "React", "Angular", "机器学习", "深度学习",
            "Python", "iOS", "Android", "Swift", "Kotlin", "PHP", "Ruby", "Go语言",
            "数据分析", "算法工程师", "嵌入式", "运维", "UI", "产品"
    );

    private boolean isRelevant(String knowledge) {
        if (knowledge == null || knowledge.isBlank()) return true; // 无标注不过滤
        for (String kw : EXCLUDE_KEYWORDS) {
            if (knowledge.contains(kw)) return false;
        }
        return true;
    }

    private boolean containsCompany(String companyName, String targetCompany){
        if (companyName == null || companyName.isBlank()) return false;
        for (String c : companyName.trim().split(",")) {
            if (c.trim().contains(targetCompany) || targetCompany.contains(c.trim())) return true;
        }
        return false;
    }


    @SuppressWarnings("unchecked")
    private Map<String, Object> fetchPage ( int page){
        try {
            Map<String, Object> resp = restTemplate.getForObject(API_URL, Map.class, page, PAGE_SIZE);
            if (resp == null || !"OK".equals(resp.get("msg"))) return null;
            return (Map<String, Object>) resp.get("data");
        } catch (Exception e) {
            log.warn("[牛客拉取] 请求失败 page={}: {}", page, e.getMessage());
            return null;
        }
    }

    public String extractTechPoints(String content) {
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
}
