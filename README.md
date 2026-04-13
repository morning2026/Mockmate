# MockMate — AI 模拟面试 Agent

**三层记忆架构 / 状态机驱动面试 / 混合检索 RAG / MCP 工具集成**

[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.5-brightgreen)](https://github.com/morning2026/MockMate)
[![Spring AI](https://img.shields.io/badge/Spring%20AI-1.0.0-blue)](https://github.com/morning2026/MockMate)
[![PGVector](https://img.shields.io/badge/PGVector-RAG-blueviolet)](https://github.com/morning2026/MockMate)
[![License](https://img.shields.io/badge/License-MIT-yellow)](https://github.com/morning2026/MockMate)

**MockMate** 是一个面向 Java 求职者的 AI 模拟面试 Agent。输入简历和目标公司，系统自动解析简历写入长期记忆，结合 Java 八股知识库混合检索召回与公司高频题库，驱动面试官 Agent 进行多轮追问，最终生成结构化评价报告并写入 Excel。

市面上的面试题库只能"刷题"，MockMate 解决的是"针对你的简历、你的项目、你的技术栈"进行有上下文感知的追问——让每次模拟都像真实面试。

## 核心亮点

**1. 三层记忆架构，驱动有记忆感知的追问**

- **短期记忆**：MessageWindowChatMemory 滑动窗口（20条）+ LLM 摘要压缩，超出窗口的历史压缩为摘要保留语义，Redis 持久化支持重启恢复
- **工作记忆**：ConcurrentHashMap 存储 JD 文本，注入每轮 Prompt，让面试官始终围绕目标岗位发问
- **长期记忆**：PGVector 持久化，LLM 自动将简历拆分为 intro / tech_stack / project / resume 四类记忆，按 sessionId 隔离，多用户并发下简历上下文完全独立

**2. 混合检索 + RRF 融合排序**

KNOWLEDGE 阶段查询重写后走 BM25 全文检索 + 向量检索双路召回，Reciprocal Rank Fusion 融合排序，命中率显著优于单路向量检索。PGVector HNSW 索引在 metadata 过滤时召回率下降，动态调大 ef_search 参数补偿。

**3. Function Calling 按需召回**

KNOWLEDGE 阶段注册 `searchKnowledge(query)` 工具，LLM 自主决定是否检索知识库及传什么 query，替代每轮固定召回，减少无效检索开销。

**4. MCP 协议集成外部工具**

Maven 多模块架构，独立 `mcp-coding-server` 以 STDIO 模式暴露工具，主程序启动时自动拉起子进程，无需额外部署：
- `fetchCodingProblems(company)`：按公司拉取高频题写入向量库，CODING 阶段语义检索注入
- `writeReport(sessionId, content)`：面试报告结构化解析后追加写入 Excel

**5. 向量库 type 隔离，精准 RAG 召回**

知识库（knowledge）、简历记忆（resume/project/tech_stack）、面经（interview_experience）、编程题（coding_problem）共用一张 vector_store 表，通过 metadata 字段严格按 type + target_company 过滤召回，避免跨类型数据污染检索结果。

**6. 状态机驱动结构化面试流程**

```
INTRO(2轮) → PROJECT(4轮) → KNOWLEDGE(4轮) → CODING(3轮) → DONE
```

后端自动计数推进阶段，CODING 阶段前端自动切换代码输入框，面试报告手动触发、严格基于对话内容生成，禁止幻觉。

## 技术栈

| 组件 | 选型 |
|:--|:--|
| 框架 | Spring Boot 3.3.5 + Spring AI 1.0.0 |
| LLM | 阿里云百炼 qwen-plus（兼容 OpenAI 接口） |
| Embedding | 阿里云百炼 text-embedding-v3（维度 1024） |
| 向量数据库 | PGVector（PostgreSQL 插件） |
| 缓存 | Redis（短期记忆持久化 + 令牌桶限流） |
| 工具协议 | Spring AI MCP（STDIO 模式） |
| 文档解析 | Apache Tika（支持 PDF/Word/图片等） |
| 前端 | 极简单页面，Spring Boot 直接托管 |
| 部署 | Docker Compose |

## 项目结构

```
Mockmate/
├── pom.xml                  # 父 pom
├── interview-agent/         # 主程序
│   └── src/
└── mcp-coding-server/       # MCP STDIO Server（主程序启动时自动拉起）
    └── src/
```

## 本地部署

### 前置条件

- JDK 17+
- Docker
- 阿里云百炼 API Key（[前往申请](https://bailian.console.aliyun.com/)，有免费额度）

### 第一步：启动数据库

```bash
docker compose up -d
```

### 第二步：手动建表

`vector_store` 由 Spring AI 自动建，只需手动建 `memory_meta`：

```sql
CREATE TABLE memory_meta (
    id             VARCHAR(255) PRIMARY KEY,
    session_id     VARCHAR(255),
    type           VARCHAR(50)  NOT NULL,
    summary        TEXT,
    target_company VARCHAR(255),
    created_at     TIMESTAMP    DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_memory_meta_session ON memory_meta(session_id);
CREATE INDEX idx_memory_meta_type    ON memory_meta(type);
```

### 第三步：配置 application.yml

```bash
cp interview-agent/src/main/resources/application-local.yml.example \
   interview-agent/src/main/resources/application.yml
```

填入你的百炼 API Key：

```yaml
spring:
  ai:
    openai:
      api-key: sk-你的百炼ApiKey
```

### 第四步：打包并启动

```bash
# 根目录一次打包两个模块
mvn package -DskipTests

# 只需启动主程序，MCP Server 自动拉起
java -jar interview-agent/target/interview-agent-0.0.1-SNAPSHOT.jar
```

访问 [http://localhost:8080](http://localhost:8080)。

### 第五步：初始化知识库（首次必须）

```bash
curl -X POST http://localhost:8080/knowledge/init
```

将 `knowledge.txt` 中约 200 条 Java 八股导入向量库，约需 1-2 分钟。

## 使用流程

```
1. 打开 http://localhost:8080
2. 粘贴简历文本 + 填写目标公司 → 点击「开始面试」
3. 与面试官多轮对话（CODING 阶段自动切换代码输入框）
4. 点击「结束面试」获取评价报告（同时写入 Excel）
```

## 接口文档

### 面试主流程

```
POST /interview/start                # 上传简历，开始面试
POST /interview/chat                 # 多轮对话
POST /interview/end                  # 结束面试，生成报告并写入 Excel
GET  /interview/status/{sessionId}   # 查看状态机状态（调试用）
```

### 知识库管理

```
POST /knowledge/init      # 从 knowledge.txt 批量导入（首次必须）
POST /knowledge/upload    # 上传 PDF/Word/图片，自动提取知识点入库（阶段六）
POST /knowledge/ask       # RAG 问答测试
POST /knowledge/add       # 写入单条知识
```

### 面经管理

```
POST /experience/upload   # 上传面经文件，自动分离技术考点和手撕题（阶段六）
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
- [x] 阶段四：查询重写 + 混合检索（BM25 + 向量 + RRF）+ Redis 限流 + 短期记忆摘要压缩
- [ ] 阶段五：MCP 工具集成（公司题库 / 报告写 Excel）+ Function Calling 按需召回
- [ ] 阶段六：知识库 & 面经文件上传（Tika 解析 + LLM 分块 / 面经双路分离）

## 常见问题

**Q: 重新导入知识库时数据重复？**

```sql
TRUNCATE TABLE vector_store;
```

然后重新调用 `/knowledge/init`。

**Q: 启动报错 `password authentication failed`？**

检查 `application.yml` 中的数据库密码是否与 `docker-compose.yml` 中的 `POSTGRES_PASSWORD` 一致（默认均为 `123456`）。

**Q: MCP Server 启动失败？**

确认已执行 `mvn package -DskipTests`，`mcp-coding-server/target/` 下存在 jar 文件。

## 贡献与支持

如果这个项目对你有帮助，请给个 Star ⭐️！
