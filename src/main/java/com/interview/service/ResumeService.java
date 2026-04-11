package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;
import com.interview.config.LlmRetryHelper;

import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ResumeService {

    private final MemoryService memoryService;
    private final ChatClient.Builder chatClientBuilder;
    private final LlmRetryHelper llmRetryHelper;

    /**
     * 解析简历文本，写入长期记忆，返回 sessionId。
     *
     * @param resumeText       简历全文
     * @param targetCompany    目标公司（可为空）
     * @param existingSessionId 若非空，先检查该 session 是否已有简历数据；
     *                          有则直接复用，跳过 LLM 解析；无则仍走解析流程并沿用该 sessionId。
     */
    public String processResume(String resumeText, String targetCompany, String existingSessionId) {

        // 复用逻辑：existingSessionId 不为空时，先查是否已有简历记忆
        if (existingSessionId != null && !existingSessionId.isBlank()) {
            boolean hasResume = memoryService.hasResumeData(existingSessionId);
            if (hasResume) {
                log.info("[简历复用] sessionId={} 已有简历数据，跳过解析", existingSessionId);
                return existingSessionId;
            }
            log.info("[简历复用] sessionId={} 无简历数据，继续解析写入", existingSessionId);
        }

        String sessionId = (existingSessionId != null && !existingSessionId.isBlank())
                ? existingSessionId
                : UUID.randomUUID().toString();

        // 用 LLM 将简历拆分为结构化记忆条目
        String extractPrompt = """
            你是专业简历结构化提取助手，只输出标准记忆条目，不输出任何多余内容。
            
            【输出格式 · 强制遵守】
            - 每行一条，格式固定：[类型]内容
            - 类型仅限四种小写：intro、tech_stack、project、resume
            - 类型与内容之间无空格、无冒号、无符号
            - 内容必须单行完成，严禁换行
            - 禁止空行、解释文字、序号、列表、注释
            
            【类型定义 · 无歧义】
            1. intro
               个人基本信息：姓名、学校、专业、学历、年级、电话、邮箱、求职意向等。
            
            2. tech_stack（全局唯一一条）
               从专业技能、项目描述、实习经历中提取所有技术，去重合并为一条。
               包含：编程语言、框架、中间件、数据库、工具、平台、云服务等。
            
            3. project（每个项目独立一条）
               项目名称 + 业务描述 + 个人职责 + 成果。
               项目中出现的技术简要提及即可，完整技术统一汇总到 tech_stack，不重复罗列。
               来源：项目经历、课程设计、比赛项目、个人项目、实习中独立负责的项目。
            
            4. resume
               除以上三类外的所有内容：
               - 实习经历（不含独立项目）
               - 获奖、证书、竞赛、荣誉
               - 校园经历、学生工作
               - 自我评价、特长、兴趣爱好
            
            【正确示例】
            [intro]张三，北京邮电大学计算机科学与技术专业大三学生
            [tech_stack]Java, Spring Boot, MySQL, Redis, Docker, Git, Linux
            [project]电商秒杀系统：实现高并发秒杀，负责核心接口与缓存优化，QPS提升明显
            [resume]2024腾讯暑期实习，获优秀实习生；校级一等奖学金
            
            【错误示例 · 严禁出现】
            [intro]: 张三（错误：多加了冒号）
            [tech stack] Java（错误：类型含空格，类型错误）
            [project]项目A
            负责开发（错误：内容换行，必须单行）
            1. [project]xxx（错误：添加了序号）
            [skill]Java（错误：类型不在规定范围内）
            tech_stackJava（错误：缺少[]包裹类型）
            
            提取规则强调：
            1. 实习中包含独立项目 → 实习背景放 resume，项目单独放 project
            2. 技术栈只在 tech_stack 完整汇总，项目中不必重复罗列
            3. 禁止重复输出相同信息
            4. 严格按格式输出，不添加任何多余内容
            
            请对以下简历进行提取：
            %s
            """.formatted(resumeText);

        String extracted = llmRetryHelper.execute(
                () -> chatClientBuilder.build().prompt(extractPrompt).call().content());

        // 1. 预处理：清理常见污染
        String cleaned = extracted
                .replaceAll("(?m)^\\s*[-•·]\\s*", "")           // 移除行首列表符号
                .replaceAll("(?m)^\\s*\\d+[.、]\\s*", "")       // 移除行首序号 1. 1、
                .replaceAll("\\[(\\w+)\\]\\s*[:：]", "[$1]")     // 移除 [type]: 的冒号
                .replaceAll("(?m)^\\s*\\[\\s*(\\w+)\\s*\\]", "[$1]"); // 清理 [ type ] 内部空格

        // 2. 解析时更宽松地提取 type
        List<String[]> entries = Arrays.stream(cleaned.split("\n"))
                .map(String::trim)
                .filter(line -> !line.isEmpty())
                .filter(line -> line.matches("^\\[\\w+\\].*"))   // 正则匹配 [word] 开头
                .map(line -> {
                    // 更健壮的解析：找到第一个 ] 的位置
                    int end = line.indexOf(']');
                    if (end == -1 || end == 0) return null;      // 防御性检查
                    String rawType = line.substring(1, end).trim().toLowerCase();
                    String content = line.substring(end + 1).trim();
                    // 3. 类型映射：容错常见变体
                    String type = switch (rawType) {
                        case "intro", "introduction", "basic", "info" -> "intro";
                        case "tech_stack", "techstack", "tech", "skills", "technology" -> "tech_stack";
                        case "project", "projects", "exp", "experience" -> "project";
                        case "resume", "other", "others", "extra" -> "resume";
                        default -> "resume";  // 兜底
                    };
                    return new String[]{type, content};
                })
                .filter(Objects::nonNull)                        // 过滤解析失败的
                .filter(e -> !e[1].isEmpty())             // 过滤掉空内容
                .toList();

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
