package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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

        List<String> chunks = lines.stream()
                .flatMap(line -> splitIntoChunks(line).stream())
                .collect(Collectors.toList());

        log.info("开始导入知识库，原始 {} 行 → 分块后 {} 条，每批 10 条", lines.size(), chunks.size());
        for (int i = 0; i < chunks.size(); i += 10) {
            List<String> batch = chunks.subList(i, Math.min(i + 10, chunks.size()));
            memoryService.addMemoryBatch(batch, "knowledge", null);
            log.info("已导入 {}/{} 条", Math.min(i + 10, chunks.size()), chunks.size());
        }
        log.info("知识库导入完成，共 {} 条", chunks.size());
        return chunks.size();
    }

    /**
     * 语义边界分块：
     * 1. 同行多条目（行中出现第二个【）→ 按【切割
     * 2. 超长条目（>200字）→ 按数字序号 > 中文分号 > 句号二次切分，每块补【分类】前缀
     * 3. 过滤 <10 字符的碎片
     */
    private static final int MAX_CHUNK_LEN = 200;
    private static final Pattern NUMBERED_SPLIT = Pattern.compile("(?=\\d+[、．.])");
    private static final Pattern CATEGORY_PREFIX = Pattern.compile("^(【[^】]+】)");

    private List<String> splitIntoChunks(String line) {
        // Step 1：同行多条目，按【切割（保留【作为每段开头）
        List<String> parts = new ArrayList<>();
        if (line.indexOf('【', 1) >= 0) {
            for (String seg : line.split("(?=【)")) {
                if (!seg.isBlank()) parts.add(seg.trim());
            }
        } else {
            parts.add(line);
        }

        // Step 2：超长条目二次切分
        List<String> result = new ArrayList<>();
        for (String part : parts) {
            if (part.length() <= MAX_CHUNK_LEN) {
                result.add(part);
                continue;
            }
            // 提取【分类】前缀，用于补充到子块
            String prefix = "";
            Matcher m = CATEGORY_PREFIX.matcher(part);
            if (m.find()) prefix = m.group(1);

            // 按数字序号切分（优先），否则按中文分号，否则按句号
            String[] subs;
            if (NUMBERED_SPLIT.split(part).length > 1) {
                subs = NUMBERED_SPLIT.split(part);
            } else if (part.contains("；")) {
                subs = part.split("；");
            } else if (part.contains("。")) {
                subs = part.split("。");
            } else {
                result.add(part);   // 无分隔符，保留原样
                continue;
            }

            final String fp = prefix;
            for (String sub : subs) {
                String s = sub.trim();
                if (s.length() < 10) continue;
                // 子块不以【开头时补前缀
                result.add(s.startsWith("【") ? s : fp + s);
            }
        }

        // Step 3：过滤碎片
        result.removeIf(s -> s.length() < 10);
        return result;
    }
}
