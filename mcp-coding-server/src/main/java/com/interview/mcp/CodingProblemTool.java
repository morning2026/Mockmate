package com.interview.mcp;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Component
public class CodingProblemTool {

    private final List<Map<String, Object>> problems;

    public CodingProblemTool(ObjectMapper objectMapper) throws IOException {
        problems = objectMapper.readValue(
                new ClassPathResource("coding_problems.json").getInputStream(),
                new TypeReference<List<Map<String, Object>>>() {}
        );
        //log.info("[MCP] 题库加载完成，共 {} 道题", problems.size());
    }

    @Tool(description = "按公司名查询高频算法题列表，返回题目标题、难度、标签和描述。company 参数为公司中文名，如 \"字节跳动\"、\"美团\"等。")
    public String fetchCodingProblems(String company) {
        List<Map<String, Object>> matched = problems.stream()
                .filter(p -> company.equals(p.get("company")))
                .sorted((a, b) -> {
                    int fa = ((Number) a.getOrDefault("frequency", 0)).intValue();
                    int fb = ((Number) b.getOrDefault("frequency", 0)).intValue();
                    return Integer.compare(fb, fa); // 频次降序
                })
                .collect(Collectors.toList());

        if (matched.isEmpty()) {
            return "未找到公司 [" + company + "] 的题目，请检查公司名称是否正确。";
        }

        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> p : matched) {
            sb.append("【").append(p.get("title")).append("】")
              .append(" 难度:").append(p.get("difficulty"))
              .append(" 频次:").append(p.get("frequency"))
              .append(" 标签:").append(p.get("tags"))
              .append("\n").append(p.get("description"))
              .append("\n\n");
        }
        return sb.toString().trim();
    }
}
