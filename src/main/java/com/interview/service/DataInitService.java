package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DataInitService {

    private final MemoryService memoryService;

    /**
     * 从 classpath:knowledge.txt 加载八股数据，以 type=knowledge 写入长期记忆。
     * 每批 10 条，符合百炼 Embedding API 限制。
     *
     * @return 实际导入的条数
     */
    public int loadFromFile() throws Exception {
        ClassPathResource resource = new ClassPathResource("knowledge.txt");
        List<String> lines;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            lines = reader.lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .collect(Collectors.toList());
        }

        if (lines.isEmpty()) {
            log.warn("knowledge.txt 为空，未导入任何数据");
            return 0;
        }

        log.info("开始导入知识库，共 {} 条，每批 10 条", lines.size());
        for (int i = 0; i < lines.size(); i += 10) {
            List<String> batch = lines.subList(i, Math.min(i + 10, lines.size()));
            memoryService.addMemoryBatch(batch, "knowledge", null);
            log.info("已导入 {}/{} 条", Math.min(i + 10, lines.size()), lines.size());
        }
        log.info("知识库导入完成");
        return lines.size();
    }
}
