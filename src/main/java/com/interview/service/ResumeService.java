package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeService {

    private final MemoryService memoryService;
    private final ChatClient.Builder chatClientBuilder;

    /**
     * 解析简历文本，生成 sessionId，拆分写入长期记忆
     * 返回 sessionId
     */
    public String processResume(String resumeText, String targetCompany) {
        String sessionId = UUID.randomUUID().toString();

        // 用 LLM 将简历拆分为结构化记忆条目
        String extractPrompt = """
                请将以下简历内容拆分为多条独立的记忆条目，每条一行，格式为：
                [类型]内容

                类型只能是以下四种之一：
                - intro：个人基本信息（姓名、学校、专业、年级等）
                - tech_stack：技术栈（编程语言、框架、工具等）
                - project：项目经历（每个项目单独一条，包含项目名、技术、职责、亮点）
                - resume：其他简历信息（实习、获奖、自我评价等）

                要求：
                1. 每条内容尽量完整独立，不要过度拆碎
                2. 项目经历每个项目单独一条
                3. 技术栈可以合并为一条
                4. 只输出条目，不要输出任何解释

                简历内容：
                %s
                """.formatted(resumeText);

        String extracted = chatClientBuilder.build()
                .prompt(extractPrompt)
                .call()
                .content();

        // 解析 LLM 输出，按行拆分
        List<String[]> entries = Arrays.stream(extracted.split("\n"))
                .map(String::trim)
                .filter(line -> line.startsWith("[") && line.contains("]"))
                .map(line -> {
                    int end = line.indexOf("]");
                    String type = line.substring(1, end).trim().toLowerCase();
                    String content = line.substring(end + 1).trim();
                    // 校验 type 合法性
                    if (!List.of("intro", "tech_stack", "project", "resume").contains(type)) {
                        type = "resume";
                    }
                    return new String[]{type, content};
                })
                .filter(e -> !e[1].isEmpty())
                .collect(Collectors.toList());

        if (entries.isEmpty()) {
            // 兜底：整段简历作为一条 resume 记忆
            memoryService.addMemory(resumeText, "resume", sessionId);
            log.warn("简历解析未提取到结构化条目，已整段存入 sessionId={}", sessionId);
        } else {
            for (String[] entry : entries) {
                memoryService.addMemory(entry[1], entry[0], sessionId);
            }
            log.info("简历解析完成，共写入 {} 条记忆，sessionId={}", entries.size(), sessionId);
        }

        // targetCompany 存入长期记忆
        if (targetCompany != null && !targetCompany.isBlank()) {
            memoryService.addMemory("目标公司：" + targetCompany, "target", sessionId);
        }

        // JD 不存向量库，由 InterviewService 持有（公司维度数据，非用户记忆）

        return sessionId;
    }
}
