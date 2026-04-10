# MockMate — AI 模拟面试 Agent

**三层记忆架构 / 状态机驱动面试 / RAG 知识库召回**

[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.5-brightgreen)](https://github.com/morning2026/MockMate)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-1.0.0-blue)](https://github.com/morning2026/MockMate)
[![PGVector](https://img.shields.io/badge/PGVector-RAG-blueviolet)](https://github.com/morning2026/MockMate)
[![License](https://img.shields.io/badge/License-MIT-yellow)](https://github.com/morning2026/MockMate)

**MockMate** 是一个面向 Java 求职者的 AI 模拟面试 Agent。输入你的简历和目标公司，系统自动解析简历写入长期记忆，结合 Java 八股知识库 RAG 召回，驱动面试官 Agent 进行多轮追问，最终生成结构化评价报告。

市面上的面试题库只能"刷题"，MockMate 解决的是"针对你的简历、你的项目、你的技术栈"进行有上下文感知的追问——让每次模拟都像真实面试。

## 核心亮点

**1. 三层记忆架构，驱动有记忆感知的追问**

不同于简单的"问答对"，MockMate 设计了三层记忆融合每轮回复：
- **短期记忆**：MessageWindowChatMemory 滑动窗口（20条），按 sessionId 隔离对话历史，保障追问连贯性
- **工作记忆**：ConcurrentHashMap 存储 JD 文本，注入每轮 Prompt，让面试官始终围绕目标岗位发问
- **长期记忆**：PGVector 持久化，LLM 自动将简历拆分为 intro / tech_stack / project / resume 四类记忆，按 sessionId 隔离，多用户并发下简历上下文完全独立

**2. 向量库 type 隔离，精准 RAG 召回**

知识库（knowledge）、简历记忆（resume/project/tech_stack）、编程题（coding_problem）共用一张 vector_store 表，通过 metadata 字段严格按 type 过滤召回，避免简历内容污染知识库检索结果——这是 RAG 工程化中容易被忽视的关键设计。

**3. 状态机驱动结构化面试流程**

```
INTRO(1轮) → PROJECT(4轮) → KNOWLEDGE(4轮) → CODING(2轮) → DONE
```

后端自动计数推进阶段，CODING 阶段前端自动切换代码输入框，面试报告手动触发、严格基于对话内容生成，禁止幻觉。

## 技术栈

| 组件 | 选型 |
|:--|:--|
| 框架 | Spring Boot 3.3.5 + Spring AI 1.0.0 |
| LLM | 阿里云百炼 qwen-plus（兼容 OpenAI 接口） |
| Embedding | 阿里云百炼 text-embedding-v3（维度 1024） |
| 向量数据库 | PGVector（PostgreSQL 插件） |
| 前端 | 极简单页面，Spring Boot 直接托管 |
| 部署 | Docker Compose |

## 开发环境

| 组件 | 版本 |
|:--|:--|
| JDK | 17+ |
| Docker | Latest |
| Maven | 3.8+ |

## 本地部署

### 前置条件

- JDK 17+
- Docker
- 阿里云百炼 API Key（[前往申请](https://bailian.console.aliyun.com/)，有免费额度）

### 第一步：启动数据库

```bash
docker compose up -d
```

启动后自动创建 `interview_db` 数据库并启用 PGVector 插件。

### 第二步：手动建表

`vector_store` 由 Spring AI 自动建，只需手动建 `memory_meta`：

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

### 第三步：配置 application.yml

```bash
cp src/main/resources/application-local.yml.example src/main/resources/application.yml
```

编辑 `application.yml`，填入你的百炼 API Key：

```yaml
spring:
  ai:
    openai:
      api-key: sk-你的百炼ApiKey
```

数据库密码默认 `123456`，与 `docker-compose.yml` 一致，无需修改。

### 第四步：启动项目

```bash
mvn clean spring-boot:run
```

看到 `Started InterviewAgentApplication` 即启动成功，访问 [http://localhost:8080](http://localhost:8080)。

### 第五步：初始化知识库（首次必须）

```bash
curl -X POST http://localhost:8080/knowledge/init
```

将 `knowledge.txt` 中约 200 条 Java 八股导入向量库，约需 1-2 分钟（受百炼 API 每批 10 条限速影响）。

## 使用流程

```
1. 打开 http://localhost:8080
2. 粘贴简历文本 + 填写目标公司 → 点击「开始面试」
3. 与面试官多轮对话（CODING 阶段自动切换代码输入框）
4. 点击「结束面试」获取评价报告
```

## 接口文档

### 面试主流程

```
POST /interview/start                # 上传简历，开始面试
POST /interview/chat                 # 多轮对话
POST /interview/end                  # 结束面试，生成报告
GET  /interview/status/{sessionId}   # 查看状态机状态（调试用）
```

### 知识库管理

```
POST /knowledge/init      # 从 knowledge.txt 批量导入（首次必须调用）
POST /knowledge/ask       # RAG 问答测试
POST /knowledge/add       # 写入单条知识
```

### 长期记忆管理

```
GET    /memory/long/list        # 查看记忆列表
DELETE /memory/long/{id}        # 删除单条
DELETE /memory/long/clear       # 批量清空
PUT    /memory/long/{id}        # 纠正记忆内容
```

## 开发规划

- [x] 阶段一：项目骨架 + PGVector + 基础 RAG 问答
- [x] 阶段二：Java 八股知识库（约 200 条）批量导入
- [x] 阶段三：三层记忆架构 + 状态机面试流程
- [ ] 阶段四：查询重写 + 混合检索（BM25 + 向量）+ Redis 限流 + 短期记忆摘要压缩
- [ ] 阶段五：MCP 集成（查公司面经 / 报告写入 Excel / Function Calling 按需召回）
- [ ] 阶段六：Multi-Agent 协作（信息收集 Agent + 知识匹配 Agent + 面试官 Agent）

## 常见问题

**Q: 重新导入知识库时数据重复？**

```sql
TRUNCATE TABLE vector_store;
```

然后重新调用 `/knowledge/init`。

**Q: 启动报错 `password authentication failed`？**

检查 `application.yml` 中的数据库密码是否与 `docker-compose.yml` 中的 `POSTGRES_PASSWORD` 一致（默认均为 `123456`）。

## 贡献与支持

如果这个项目对你有帮助，请给个 Star ⭐️！
