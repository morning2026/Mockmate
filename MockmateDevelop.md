# MockMate — AI 模拟面试 Agent

## 项目背景

这是一个面向 Java 求职者的**面试模拟 Agent**，作者是一名转码中的大三学生，目标是秋招中小厂 Java 后端岗位。

本项目是简历上的第二个项目（第一个是黑马点评改版的高并发电商秒杀平台），用于展示对 Agent 架构的理解，与第一个项目形成技术层次感。

---

## 最终目标功能

```
输入：用户简历文本 + 目标公司名
流程：
  Agent A（信息收集）：MCP 查公司面经 → 提取高频考点
  Agent B（知识匹配）：从 Java 八股知识库 RAG 召回相关内容
  Agent C（面试官）  ：结合简历 + 高频考点 → 生成模拟问题 → 多轮对话追问
输出：模拟面试对话 + 最终反馈报告
```

---

## 技术栈

| 组件 | 选型 | 说明 |
|------|------|------|
| 框架 | Spring Boot 3.3.5 + Spring AI 1.0.0 | Spring AI 对 RAG/MCP/Agent 支持完整 |
| LLM | 阿里云百炼 qwen-plus | 兼容 OpenAI 接口，免费额度多 |
| Embedding | 阿里云百炼 text-embedding-v3 | 维度 1024 |
| 向量数据库 | PGVector（PostgreSQL 插件） | 不额外引入新中间件 |
| 数据库 | PostgreSQL，运行在 Linux 虚拟机 Docker 中 | 外部访问 localhost:5432，数据库名 interview_db |

---

## 项目结构

```
interview-agent/
├── pom.xml
└── src/main/
    ├── java/com/interview/
    │   ├── InterviewAgentApplication.java
    │   ├── config/
    │   │   └── MemoryConfig.java          # ChatMemory bean（MessageWindowChatMemory，窗口20条）
    │   ├── controller/
    │   │   ├── KnowledgeController.java   # /knowledge/* 知识库问答 + 初始化导入
    │   │   ├── MemoryController.java      # /memory/* 长期/短期记忆管理
    │   │   └── InterviewController.java   # /interview/* 面试主流程
    │   ├── model/
    │   │   └── MemoryMeta.java            # 记忆元数据模型
    │   └── service/
    │       ├── DataInitService.java       # 从 knowledge.txt 批量导入（每批10条）
    │       ├── KnowledgeService.java      # RAG 问答，检索时过滤 type=knowledge
    │       ├── MemoryService.java         # 长期记忆 CRUD（PGVector + memory_meta）
    │       ├── ResumeService.java         # 简历解析 → LLM 拆分 → 写长期记忆
    │       ├── InterviewService.java      # 面试官 Agent（状态机 + 三层记忆整合）
    │       └── InterviewPhase.java        # 面试阶段枚举（INTRO/PROJECT/KNOWLEDGE/CODING/DONE）
    └── resources/
        ├── application.yml
        ├── knowledge.txt                  # Java 八股知识库，约200条，每行一条
        └── static/
            └── index.html                 # 极简前端（单页面，Spring Boot 直接托管）
```

---

## 数据库表

### vector_store（Spring AI 自动建）
存储所有向量数据，metadata 字段（JSONB）中包含：
- `type`：记忆类型，目前有 `knowledge`（八股）、后续会有 `resume` / `project` / `tech_stack` / `intro`
- `session_id`：会话 ID，知识库条目为 null，用户个人记忆绑定具体 session

### memory_meta（手动建）
存储记忆的可读摘要，用于 list 接口展示，避免直接查向量表。

```sql
CREATE TABLE memory_meta (
    id          VARCHAR(255) PRIMARY KEY,
    session_id  VARCHAR(255),
    type        VARCHAR(50)  NOT NULL,
    summary     TEXT,
    created_at  TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_memory_meta_session ON memory_meta(session_id);
CREATE INDEX idx_memory_meta_type    ON memory_meta(type);
```

---

## 环境配置

### 数据库

PostgreSQL + PGVector 跑在 Linux 虚拟机的 Docker 中：
- 外部访问地址：`localhost:5432`
- 数据库名：`interview_db`（需手动创建）
- 用户名/密码：`postgres / 123456`

### API Key

在 `application.yml` 中替换，或设置环境变量：
```
DASHSCOPE_API_KEY=你的百炼ApiKey
```

百炼控制台：https://bailian.console.aliyun.com/

---

## 当前可用接口

### 知识库

```
POST /knowledge/init          # 从 knowledge.txt 批量导入（每批10条，适配百炼限制）
POST /knowledge/add           # 写入单条知识  body: {"content": "..."}
POST /knowledge/add-batch     # 批量写入      body: {"contents": ["...", "..."]}
POST /knowledge/ask           # RAG 问答      body: {"question": "..."}
```

### 长期记忆

```
POST   /memory/long/add              # 写入长期记忆  body: {"content":"...","type":"resume","sessionId":"xxx"}
GET    /memory/long/list             # 查看列表      ?sessionId=xxx&type=resume（参数可选）
DELETE /memory/long/{id}             # 删除单条
DELETE /memory/long/clear            # 批量清空      ?sessionId=xxx&type=resume（参数可选）
PUT    /memory/long/{id}             # 纠正记忆      body: {"content":"...","sessionId":"xxx","type":"project"}
```

### 短期记忆

```
DELETE /memory/short/clear           # 清空对话历史  ?sessionId=xxx
```

### 面试主流程

```
POST /interview/start                # 上传简历，开始面试
                                     # body: {"resume":"...","targetCompany":"字节跳动","jobDescription":"..."}
                                     # resp: {"sessionId":"uuid","greeting":"面试官开场白"}

POST /interview/chat                 # 多轮面试对话
                                     # body: {"sessionId":"xxx","message":"用户回答"}
                                     # resp: {"reply":"...","phase":"PROJECT","nextPhase":"KNOWLEDGE","turn":2,"finished":false}

POST /interview/end                  # 手动结束面试，生成评价报告
                                     # body: {"sessionId":"xxx"}
                                     # resp: {"report":"## 总体评价\n..."}

GET  /interview/status/{sessionId}   # 调试：查看当前状态机状态
                                     # resp: {"phase":"PROJECT","turn":2,"maxTurns":4,"turnsLeft":2}
```

---

## 开发阶段规划

- [x] **阶段一**：项目骨架 + PGVector 配置 + 基础 RAG 问答链路
- [x] **阶段二**：整理 Java 八股数据（约200条），批量导入向量库，知识库作为 type=knowledge 存储
- [x] **阶段三（记忆基础设施）**：三层记忆架构落地
  - 短期记忆：`MessageWindowChatMemory`（窗口20条，按 sessionId 隔离）
  - 工作记忆：内存 Map（JD 存储，阶段四由 MCP 替换）
  - 长期记忆：PGVector + memory_meta，支持元数据过滤检索、CRUD、按 type/sessionId 隔离
- [x] **阶段三（Agent Loop）**：简历上传 → sessionId → 写长期记忆 → 多轮模拟面试
  - 简历 LLM 解析拆分为 intro/tech_stack/project/resume 四类记忆
  - 面试状态机：INTRO(1轮) → PROJECT(4轮) → KNOWLEDGE(4轮) → CODING(2轮) → DONE
  - 知识库 RAG 检索严格按 type=knowledge 过滤，CODING 阶段预留 type=coding_problem 接口（阶段四填充）
  - 面试报告手动触发，严格基于对话内容，禁止幻觉
  - 极简前端：简历上传 + 对话 + 报告，CODING 阶段自动切换代码输入框
- [ ] **阶段四（RAG 增强 + 限流保护）**：
  - **查询重写**：用户回答 → LLM 改写为检索友好 query，再召回八股知识，提升问题针对性
  - **混合检索（BM25 + 向量）**：PGVector 全文检索 + 语义检索双路召回，提升知识库命中率
  - **语义分块**：knowledge.txt 改为按语义边界分块，替代当前按行切割策略
  - **Redis 令牌桶限流**：按 sessionId 限制请求频率，防止刷接口消耗 Token，保障服务可用性
  - **短期记忆升级**：滑动窗口 + LLM 摘要压缩，超出窗口的历史压缩为摘要保留语义，替换 Redis 存储支持重启恢复
- [ ] **阶段五（MCP 集成）**：
  - 通过 MCP 协议查询目标公司面经，自动提取高频考点注入面试上下文
  - 接入 CodeTop 公司高频代码题（type=coding_problem），填充 CODING 阶段题库
  - 面试结束后通过 MCP 自动将评估报告写入 Excel，实现数据可视化归档
  - **Function Calling 按需召回**：KNOWLEDGE 阶段由 LLM 主动决定是否查知识库及查什么，替代每轮固定召回
- [ ] **阶段六（Multi-Agent 协作）**：
  - Agent A（信息收集）：MCP 查公司面经 → 提取高频考点
  - Agent B（知识匹配）：RAG 召回相关八股 + 混合检索增强
  - Agent C（面试官）：结合简历 + 高频考点 → 多轮追问
  - 最终输出结构化面试反馈报告

---

## 注意事项

- Spring AI 1.0.0 依赖命名：`spring-ai-starter-model-openai`、`spring-ai-starter-vector-store-pgvector`
- 百炼 Embedding API 单次最多 10 条，`DataInitService` 已做分批处理
- 百炼接口地址：`https://dashscope.aliyuncs.com/compatible-mode/v1`
- `knowledge.txt` 格式：每行一条，`【分类】内容`，`#` 开头为注释行自动跳过
- `logging.level.org.springframework.ai: DEBUG` 开发阶段保持开启
- `memory_meta` 表需手动建（见上方 SQL），`vector_store` 由 Spring AI 自动建
- 重新导入知识库前需先 `TRUNCATE TABLE vector_store` 清空旧数据

---

## 面试流程设计

### 状态机

```
INTRO(1轮) → PROJECT(4轮) → KNOWLEDGE(4轮) → CODING(2轮) → DONE
```

每轮由用户发一条消息触发，后端计数，达到上限自动推进阶段。轮数在 `InterviewService.PHASE_MAX_TURNS` 中配置。

### 记忆分层

| 层级 | 实现 | 内容 | 生命周期 |
|------|------|------|----------|
| 短期记忆 | `MessageWindowChatMemory`（窗口20条） | 对话历史 | 会话内 |
| 工作记忆 | 内存 `ConcurrentHashMap` | JD 文本 | 进程内，阶段四由 MCP 替换 |
| 长期记忆 | PGVector + memory_meta | 简历/项目/技术栈 | 持久化 |

### 向量库 type 隔离

| type | 内容 | 检索阶段 |
|------|------|----------|
| `knowledge` | Java 八股（约200条） | KNOWLEDGE 阶段 |
| `resume/project/tech_stack/intro` | 用户简历记忆 | 每轮召回简历上下文 |
| `target` | 目标公司 | 简历解析时写入 |
| `coding_problem` | 公司高频代码题（阶段四填充） | CODING 阶段（预留接口） |

### 调试

```bash
# 查看当前状态机状态
GET /interview/status/{sessionId}
# → {"phase":"PROJECT","turn":2,"maxTurns":4,"turnsLeft":2}

# Spring Boot 日志关键字
[状态机] sessionId=xxx | 当前阶段 PROJECT | turn=2/4
[状态机] sessionId=xxx | 阶段推进 PROJECT → KNOWLEDGE | 本阶段共 4 轮
```

### chat 接口响应字段说明

```json
{
  "reply": "面试官本轮回复",
  "phase": "PROJECT",
  "_comment_1": "本轮实际使用的阶段（与 LLM 问题一致）",
  "nextPhase": "KNOWLEDGE", 
  "_comment_2": "下一轮将进入的阶段（前端用于提前切换代码框）",
  "turn": 2,                
  "_comment_3": "当前阶段已用轮数",
  "finished": false,         
  "_comment_4": "始终 false，报告由用户手动触发"
}
```
