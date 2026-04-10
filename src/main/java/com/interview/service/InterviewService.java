package com.interview.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewService {

    private final ChatClient.Builder chatClientBuilder;
    private final ChatMemory chatMemory;
    private final MemoryService memoryService;
    private final QueryRewriteService queryRewriteService;

    // 公司 JD，阶段四由 MCP 替换
    private final Map<String, String> jdStore = new ConcurrentHashMap<>();
    // 面试阶段状态
    private final Map<String, InterviewPhase> phaseStore = new ConcurrentHashMap<>();
    // 当前阶段已用轮数
    private final Map<String, Integer> turnStore = new ConcurrentHashMap<>();

    // 每个阶段最多几轮（兜底上限）
    private static final Map<InterviewPhase, Integer> PHASE_MAX_TURNS = Map.of(
            InterviewPhase.INTRO,      1,
            InterviewPhase.PROJECT,    4,
            InterviewPhase.KNOWLEDGE,  4,
            InterviewPhase.CODING,     2
    );

    public void registerJd(String sessionId, String jobDescription) {
        if (jobDescription != null && !jobDescription.isBlank()) {
            jdStore.put(sessionId, jobDescription);
        }
    }

    /** 调试用：返回当前 phase / turn / maxTurns */
    public Map<String, Object> getStatus(String sessionId) {
        InterviewPhase phase = phaseStore.getOrDefault(sessionId, InterviewPhase.INTRO);
        int turn = turnStore.getOrDefault(sessionId, 0);
        int max = PHASE_MAX_TURNS.getOrDefault(phase, 99);
        Map<String, Object> status = new java.util.LinkedHashMap<>();
        status.put("phase", phase.name());
        status.put("turn", turn);
        status.put("maxTurns", max);
        status.put("turnsLeft", max - turn);
        return status;
    }

    public String startInterview(String sessionId) {
        phaseStore.put(sessionId, InterviewPhase.INTRO);
        turnStore.put(sessionId, 0);

        String resumeContext = buildResumeContext(sessionId);
        String jdContext = buildJdContext(sessionId);

        String prompt = """
                你是一位严格但友善的 Java 后端技术面试官，现在开始面试。
                生成一段简短的开场白（1-2句话），然后请候选人做自我介绍。
                不要废话，直接开始。

                候选人简历信息（仅供参考，不要在开场白中提及细节）：
                %s

                公司招聘JD：
                %s
                """.formatted(resumeContext, jdContext);

        String greeting = chatClientBuilder.build().prompt(prompt).call().content();
        chatMemory.add(sessionId, List.of(new AssistantMessage(greeting)));
        return greeting;
    }

    /**
     * 多轮面试对话，返回 {reply, phase, finished} 或含 autoReply
     */
    public Map<String, Object> chat(String sessionId, String userMessage) {
        InterviewPhase phase = phaseStore.getOrDefault(sessionId, InterviewPhase.INTRO);
        int turn = turnStore.getOrDefault(sessionId, 0);

        String resumeContext = buildResumeContext(sessionId);
        String jdContext = buildJdContext(sessionId);

        // KNOWLEDGE 阶段：查询重写 + 混合检索（BM25 + 向量）双路召回
        // CODING 阶段：检索公司高频题，type=coding_problem（阶段五接入 MCP 后填充数据）
        String knowledgeContext = "";
        if (phase == InterviewPhase.KNOWLEDGE) {
            String rewrittenQuery = queryRewriteService.rewrite(userMessage);
            List<Document> knowledgeDocs = memoryService.hybridSearchKnowledge(rewrittenQuery, 5);
            knowledgeContext = knowledgeDocs.stream().map(Document::getText).collect(Collectors.joining("\n"));
        } else if (phase == InterviewPhase.CODING) {
            // 阶段五：从 type=coding_problem 按 targetCompany 检索高频题，此处暂留空
            knowledgeContext = "";
        }

        String systemPrompt = buildSystemPrompt(phase, turn, resumeContext, jdContext, knowledgeContext);

        chatMemory.add(sessionId, List.of(new UserMessage(userMessage)));
        List<Message> history = chatMemory.get(sessionId);

        String reply = chatClientBuilder.build()
                .prompt()
                .system(systemPrompt)
                .messages(history)
                .call()
                .content();

        chatMemory.add(sessionId, List.of(new AssistantMessage(reply)));

        // ============================================================
        // 【核心状态机】阶段推进逻辑 —— 如果面试流程有问题，从这里改
        // 规则：本轮 turn+1，达到当前阶段上限就推进到下一阶段
        // PHASE_MAX_TURNS: INTRO=1, PROJECT=4, KNOWLEDGE=4, CODING=2
        // ============================================================
        int nextTurn = turn + 1;
        InterviewPhase nextPhase = phase;

        if (nextTurn >= PHASE_MAX_TURNS.getOrDefault(phase, 99)) {
            nextPhase = phase.next();
            phaseStore.put(sessionId, nextPhase);
            turnStore.put(sessionId, 0);
            log.info("[状态机] sessionId={} | 阶段推进 {} → {} | 本阶段共 {} 轮",
                    sessionId, phase, nextPhase, nextTurn);
        } else {
            turnStore.put(sessionId, nextTurn);
            log.info("[状态机] sessionId={} | 当前阶段 {} | turn={}/{}",
                    sessionId, phase, nextTurn, PHASE_MAX_TURNS.getOrDefault(phase, 99));
        }
        // ============================================================

        Map<String, Object> result = new java.util.HashMap<>();
        result.put("reply", reply);
        result.put("phase", phase.name());      // 返回本轮实际使用的阶段，与 LLM 问题一致
        result.put("nextPhase", nextPhase.name()); // 下一轮将进入的阶段（供调试）
        result.put("turn", turnStore.getOrDefault(sessionId, 0));
        result.put("finished", false);
        return result;
    }

    /**
     * 生成面试报告（严格基于对话内容，不幻觉）
     */
    public String generateReport(String sessionId) {
        String jdContext = buildJdContext(sessionId);

        List<Message> history = chatMemory.get(sessionId);
        String dialogue = history.stream()
                .map(m -> {
                    String role = m instanceof UserMessage ? "候选人" : "面试官";
                    return role + "：" + m.getText();
                })
                .collect(Collectors.joining("\n\n"));

        String prompt = """
                你是一位资深 Java 技术面试官，请根据以下面试对话生成评价报告。

                %s

                面试对话记录：
                %s

                严格要求（违反则报告无效）：
                - 只评价对话中实际出现的问题和回答，不得评价对话中未涉及的内容
                - 技术能力评分只针对对话中考察到的维度，未考察的维度写"未考察"
                - 如果某阶段面试官已出题但候选人尚未作答（面试提前结束），该维度也写"未完成"
                - 薄弱环节只列出候选人在对话中回答不好的具体问题，不得根据简历推断
                - 改进建议必须对应薄弱环节，不得凭空添加

                请按以下格式输出：

                ## 总体评价
                （2-3句话，基于对话表现）

                ## 技术能力评分
                - 基础知识掌握：X/10 或 未考察
                - 项目经验深度：X/10 或 未考察
                - 代码/算法能力：X/10 或 未考察
                - 表达清晰度：X/10

                ## 表现亮点
                （对话中回答较好的具体问题，最多3条）

                ## 薄弱环节
                （对话中回答不好的具体问题，最多3条）

                ## 改进建议
                （针对薄弱环节的具体学习建议）

                ## 面试结论
                （建议是否通过）
                """.formatted(jdContext.isBlank() ? "" : jdContext + "\n", dialogue);

        return chatClientBuilder.build().prompt(prompt).call().content();
    }

    private String buildSystemPrompt(InterviewPhase phase, int turn,
                                     String resumeContext, String jdContext, String knowledgeContext) {
        String phaseInstruction = switch (phase) {
            case INTRO -> """
                    【当前阶段：自我介绍】
                    候选人正在做自我介绍。听完后直接问下一个问题，不要说"好的""接下来"等过渡语。
                    """;
            case PROJECT -> """
                    【当前阶段：项目考察，第 %d/%d 轮】
                    深挖候选人的项目经历：技术选型原因、遇到的难点、如何解决、性能数据等。
                    直接提问，不要说"好的，我们进入项目环节"之类的过渡语。
                    """.formatted(turn + 1, PHASE_MAX_TURNS.get(InterviewPhase.PROJECT));
            case KNOWLEDGE -> """
                    【当前阶段：技术八股，第 %d/%d 轮】
                    必须从下面的知识点列表中选一条，考察候选人对该知识点的概念理解和原理。
                    严格要求：
                    - 只问概念、原理、区别、使用场景，不要要求候选人写任何代码
                    - 不要出编程题，不要说"请手写"、"请实现"、"写出代码"
                    - 不要出场景题，不要自己发挥，严格基于以下知识点提问
                    直接提问，不要说"好的，我们进入八股环节"之类的过渡语。

                    可选知识点（从中选一条）：
                    %s
                    """.formatted(turn + 1, PHASE_MAX_TURNS.get(InterviewPhase.KNOWLEDGE), knowledgeContext);
            case CODING -> """
                    【当前阶段：手撕代码，第 %d/%d 轮】
                    出一道 Java 后端工程师常考的编程题，题目类型必须是以下之一：
                    - 手写常用数据结构或算法（如 LRU 缓存、手写线程池、手写阻塞队列）
                    - 手写设计模式（如单例、观察者）
                    - 简单算法（链表反转、二分查找、字符串处理）
                    不要出纯 LeetCode 算法题（如动态规划、图论）。
                    要求候选人先描述思路，再写 Java 代码。
                    直接出题，不要说"好的，我们进入代码环节"之类的过渡语。
                    """.formatted(turn + 1, PHASE_MAX_TURNS.get(InterviewPhase.CODING));
            case DONE -> """
                    【面试结束】
                    面试已经结束，说一句简短温暖的结束语（1-2句话）。
                    注意：不要回答任何技术问题，不要提问，只说结束语。
                    """;
        };

        return """
                你是一位严格但友善的 Java 后端技术面试官。
                每次只问一个问题，不要一次抛出多个问题。

                候选人简历信息：
                %s

                %s

                %s
                """.formatted(resumeContext, jdContext, phaseInstruction);
    }

    private String buildResumeContext(String sessionId) {
        List<Document> docs = memoryService.searchMemories("简历 项目 技术栈", null, sessionId, 8);
        if (docs.isEmpty()) return "（暂无简历信息）";
        return docs.stream().map(Document::getText).collect(Collectors.joining("\n"));
    }

    private String buildJdContext(String sessionId) {
        String jd = jdStore.get(sessionId);
        if (jd == null || jd.isBlank()) return "";
        return "岗位 JD：\n" + jd;
    }
}


@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewService {

    private final ChatClient.Builder chatClientBuilder;
    private final ChatMemory chatMemory;
    private final MemoryService memoryService;

    // 公司 JD，阶段四由 MCP 替换
    private final Map<String, String> jdStore = new ConcurrentHashMap<>();
    // 面试阶段状态
    private final Map<String, InterviewPhase> phaseStore = new ConcurrentHashMap<>();
    // 当前阶段已用轮数
    private final Map<String, Integer> turnStore = new ConcurrentHashMap<>();

    // 每个阶段最多几轮（兜底上限）
    private static final Map<InterviewPhase, Integer> PHASE_MAX_TURNS = Map.of(
            InterviewPhase.INTRO,      1,
            InterviewPhase.PROJECT,    4,
            InterviewPhase.KNOWLEDGE,  4,
            InterviewPhase.CODING,     2
    );

    public void registerJd(String sessionId, String jobDescription) {
        if (jobDescription != null && !jobDescription.isBlank()) {
            jdStore.put(sessionId, jobDescription);
        }
    }

    /** 调试用：返回当前 phase / turn / maxTurns */
    public Map<String, Object> getStatus(String sessionId) {
        InterviewPhase phase = phaseStore.getOrDefault(sessionId, InterviewPhase.INTRO);
        int turn = turnStore.getOrDefault(sessionId, 0);
        int max = PHASE_MAX_TURNS.getOrDefault(phase, 99);
        Map<String, Object> status = new java.util.LinkedHashMap<>();
        status.put("phase", phase.name());
        status.put("turn", turn);
        status.put("maxTurns", max);
        status.put("turnsLeft", max - turn);
        return status;
    }

    public String startInterview(String sessionId) {
        phaseStore.put(sessionId, InterviewPhase.INTRO);
        turnStore.put(sessionId, 0);

        String resumeContext = buildResumeContext(sessionId);
        String jdContext = buildJdContext(sessionId);

        String prompt = """
                你是一位严格但友善的 Java 后端技术面试官，现在开始面试。
                生成一段简短的开场白（1-2句话），然后请候选人做自我介绍。
                不要废话，直接开始。

                候选人简历信息（仅供参考，不要在开场白中提及细节）：
                %s
                
                公司招聘JD：
                %s
                """.formatted(resumeContext, jdContext);

        String greeting = chatClientBuilder.build().prompt(prompt).call().content();
        chatMemory.add(sessionId, List.of(new AssistantMessage(greeting)));
        return greeting;
    }

    /**
     * 多轮面试对话，返回 {reply, phase, finished} 或含 autoReply
     */
    public Map<String, Object> chat(String sessionId, String userMessage) {
        InterviewPhase phase = phaseStore.getOrDefault(sessionId, InterviewPhase.INTRO);
        int turn = turnStore.getOrDefault(sessionId, 0);

        String resumeContext = buildResumeContext(sessionId);
        String jdContext = buildJdContext(sessionId);

        // KNOWLEDGE 阶段：用固定技术关键词检索八股，严格过滤 type=knowledge
        // CODING 阶段：检索公司高频题，type=coding_problem（阶段四接入 MCP 后填充数据）
        // 其他阶段不需要知识库
        String knowledgeContext = "";
        if (phase == InterviewPhase.KNOWLEDGE) {
            List<Document> knowledgeDocs = memoryService.searchMemories(
                    "Java 并发 JVM 集合 Spring MySQL Redis Linux 计算机网络 操作系统 Spring 消息队列 设计模式", "knowledge", null, 5);
            knowledgeContext = knowledgeDocs.stream().map(Document::getText).collect(Collectors.joining("\n"));
        } else if (phase == InterviewPhase.CODING) {
            // 阶段四：从 type=coding_problem 按 targetCompany 检索高频题，此处暂留空
            knowledgeContext = "";
        }

        String systemPrompt = buildSystemPrompt(phase, turn, resumeContext, jdContext, knowledgeContext);

        chatMemory.add(sessionId, List.of(new UserMessage(userMessage)));
        List<Message> history = chatMemory.get(sessionId);

        String reply = chatClientBuilder.build()
                .prompt()
                .system(systemPrompt)
                .messages(history)
                .call()
                .content();

        chatMemory.add(sessionId, List.of(new AssistantMessage(reply)));

        // ============================================================
        // 【核心状态机】阶段推进逻辑 —— 如果面试流程有问题，从这里改
        // 规则：本轮 turn+1，达到当前阶段上限就推进到下一阶段
        // PHASE_MAX_TURNS: INTRO=1, PROJECT=4, KNOWLEDGE=4, CODING=2
        // ============================================================
        int nextTurn = turn + 1;
        InterviewPhase nextPhase = phase;

        if (nextTurn >= PHASE_MAX_TURNS.getOrDefault(phase, 99)) {
            nextPhase = phase.next();
            phaseStore.put(sessionId, nextPhase);
            turnStore.put(sessionId, 0);
            log.info("[状态机] sessionId={} | 阶段推进 {} → {} | 本阶段共 {} 轮",
                    sessionId, phase, nextPhase, nextTurn);
        } else {
            turnStore.put(sessionId, nextTurn);
            log.info("[状态机] sessionId={} | 当前阶段 {} | turn={}/{}",
                    sessionId, phase, nextTurn, PHASE_MAX_TURNS.getOrDefault(phase, 99));
        }
        // ============================================================

        Map<String, Object> result = new java.util.HashMap<>();
        result.put("reply", reply);
        result.put("phase", phase.name());      // 返回本轮实际使用的阶段，与 LLM 问题一致
        result.put("nextPhase", nextPhase.name()); // 下一轮将进入的阶段（供调试）
        result.put("turn", turnStore.getOrDefault(sessionId, 0));
        result.put("finished", false);
        return result;
    }

    /**
     * 生成面试报告（严格基于对话内容，不幻觉）
     */
    public String generateReport(String sessionId) {
        String jdContext = buildJdContext(sessionId);

        List<Message> history = chatMemory.get(sessionId);
        String dialogue = history.stream()
                .map(m -> {
                    String role = m instanceof UserMessage ? "候选人" : "面试官";
                    return role + "：" + m.getText();
                })
                .collect(Collectors.joining("\n\n"));

        String prompt = """
                你是一位资深 Java 技术面试官，请根据以下面试对话生成评价报告。

                %s

                面试对话记录：
                %s

                严格要求（违反则报告无效）：
                - 只评价对话中实际出现的问题和回答，不得评价对话中未涉及的内容
                - 技术能力评分只针对对话中考察到的维度，未考察的维度写"未考察"
                - 如果某阶段面试官已出题但候选人尚未作答（面试提前结束），该维度也写"未完成"
                - 薄弱环节只列出候选人在对话中回答不好的具体问题，不得根据简历推断
                - 改进建议必须对应薄弱环节，不得凭空添加

                请按以下格式输出：

                ## 总体评价
                （2-3句话，基于对话表现）

                ## 技术能力评分
                - 基础知识掌握：X/10 或 未考察
                - 项目经验深度：X/10 或 未考察
                - 代码/算法能力：X/10 或 未考察
                - 表达清晰度：X/10

                ## 表现亮点
                （对话中回答较好的具体问题，最多3条）

                ## 薄弱环节
                （对话中回答不好的具体问题，最多3条）

                ## 改进建议
                （针对薄弱环节的具体学习建议）

                ## 面试结论
                （建议是否通过）
                """.formatted(jdContext.isBlank() ? "" : jdContext + "\n", dialogue);

        return chatClientBuilder.build().prompt(prompt).call().content();
    }

    private String buildSystemPrompt(InterviewPhase phase, int turn,
                                     String resumeContext, String jdContext, String knowledgeContext) {
        String phaseInstruction = switch (phase) {
            case INTRO -> """
                    【当前阶段：自我介绍】
                    候选人正在做自我介绍。听完后直接问下一个问题，不要说"好的""接下来"等过渡语。
                    """;
            case PROJECT -> """
                    【当前阶段：项目考察，第 %d/%d 轮】
                    深挖候选人的项目经历：技术选型原因、遇到的难点、如何解决、性能数据等。
                    直接提问，不要说"好的，我们进入项目环节"之类的过渡语。
                    """.formatted(turn + 1, PHASE_MAX_TURNS.get(InterviewPhase.PROJECT));
            case KNOWLEDGE -> """
                    【当前阶段：技术八股，第 %d/%d 轮】
                    必须从下面的知识点列表中选一条，考察候选人对该知识点的概念理解和原理。
                    严格要求：
                    - 只问概念、原理、区别、使用场景，不要要求候选人写任何代码
                    - 不要出编程题，不要说"请手写"、"请实现"、"写出代码"
                    - 不要出场景题，不要自己发挥，严格基于以下知识点提问
                    直接提问，不要说"好的，我们进入八股环节"之类的过渡语。

                    可选知识点（从中选一条）：
                    %s
                    """.formatted(turn + 1, PHASE_MAX_TURNS.get(InterviewPhase.KNOWLEDGE), knowledgeContext);
            case CODING -> """
                    【当前阶段：手撕代码，第 %d/%d 轮】
                    出一道 Java 后端工程师常考的编程题，题目类型必须是以下之一：
                    - 手写常用数据结构或算法（如 LRU 缓存、手写线程池、手写阻塞队列）
                    - 手写设计模式（如单例、观察者）
                    - 简单算法（链表反转、二分查找、字符串处理）
                    不要出纯 LeetCode 算法题（如动态规划、图论）。
                    要求候选人先描述思路，再写 Java 代码。
                    直接出题，不要说"好的，我们进入代码环节"之类的过渡语。
                    """.formatted(turn + 1, PHASE_MAX_TURNS.get(InterviewPhase.CODING));
            case DONE -> """
                    【面试结束】
                    面试已经结束，说一句简短温暖的结束语（1-2句话）。
                    注意：不要回答任何技术问题，不要提问，只说结束语。
                    """;
        };

        return """
                你是一位严格但友善的 Java 后端技术面试官。
                每次只问一个问题，不要一次抛出多个问题。

                候选人简历信息：
                %s

                %s

                %s
                """.formatted(resumeContext, jdContext, phaseInstruction);
    }

    private String buildResumeContext(String sessionId) {
        List<Document> docs = memoryService.searchMemories("简历 项目 技术栈", null, sessionId, 8);
        if (docs.isEmpty()) return "（暂无简历信息）";
        return docs.stream().map(Document::getText).collect(Collectors.joining("\n"));
    }

    private String buildJdContext(String sessionId) {
        String jd = jdStore.get(sessionId);
        if (jd == null || jd.isBlank()) return "";
        return "岗位 JD：\n" + jd;
    }
}
