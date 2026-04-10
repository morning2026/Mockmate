package com.interview.service;

import com.interview.model.MemoryMeta;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryService {

    private final VectorStore vectorStore;
    private final JdbcTemplate jdbcTemplate;

    private static final int EF_SEARCH_DEFAULT     = 40;
    private static final int EF_SEARCH_ONE_FILTER  = 100;
    private static final int EF_SEARCH_TWO_FILTERS = 200;

    /**
     * 写入单条长期记忆，返回文档 ID
     */
    public String addMemory(String content, String type, String sessionId) {
        String id = UUID.randomUUID().toString();
        Document doc = buildDocument(id, content, type, sessionId);
        vectorStore.add(List.of(doc));
        insertMeta(id, sessionId, type, content);
        return id;
    }

    /**
     * 批量写入长期记忆（调用方负责控制每批不超过 10 条）
     */
    public int addMemoryBatch(List<String> contents, String type, String sessionId) {
        List<Document> docs = new ArrayList<>();
        List<Object[]> metaRows = new ArrayList<>();

        for (String content : contents) {
            String id = UUID.randomUUID().toString();
            docs.add(buildDocument(id, content, type, sessionId));
            metaRows.add(new Object[]{id, sessionId, type, summary(content), LocalDateTime.now()});
        }

        vectorStore.add(docs);
        jdbcTemplate.batchUpdate(
                "INSERT INTO memory_meta(id, session_id, type, summary, created_at) VALUES (?,?,?,?,?)",
                metaRows
        );
        return docs.size();
    }

    /**
     * 查询 memory_meta，sessionId / type 均可为 null（不过滤）
     */
    public List<MemoryMeta> listMemories(String sessionId, String type) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, session_id, type, summary, created_at FROM memory_meta WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (sessionId != null) { sql.append(" AND session_id = ?"); params.add(sessionId); }
        if (type != null)      { sql.append(" AND type = ?");       params.add(type); }
        sql.append(" ORDER BY created_at DESC");

        return jdbcTemplate.query(sql.toString(), params.toArray(), (rs, i) -> new MemoryMeta(
                rs.getString("id"),
                rs.getString("session_id"),
                rs.getString("type"),
                rs.getString("summary"),
                rs.getTimestamp("created_at").toLocalDateTime()
        ));
    }

    /**
     * 按 ID 删除单条记忆
     */
    public void deleteMemory(String id) {
        vectorStore.delete(List.of(id));
        jdbcTemplate.update("DELETE FROM memory_meta WHERE id = ?", id);
    }

    /**
     * 批量清空：sessionId / type 均可为 null
     */
    public void clearMemories(String sessionId, String type) {
        StringBuilder selectSql = new StringBuilder("SELECT id FROM memory_meta WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (sessionId != null) { selectSql.append(" AND session_id = ?"); params.add(sessionId); }
        if (type != null)      { selectSql.append(" AND type = ?");       params.add(type); }

        List<String> ids = jdbcTemplate.queryForList(selectSql.toString(), params.toArray(), String.class);
        if (ids.isEmpty()) return;

        vectorStore.delete(ids);

        StringBuilder deleteSql = new StringBuilder("DELETE FROM memory_meta WHERE 1=1");
        if (sessionId != null) deleteSql.append(" AND session_id = ?");
        if (type != null)      deleteSql.append(" AND type = ?");
        jdbcTemplate.update(deleteSql.toString(), params.toArray());
        log.info("已清空 {} 条记忆 (sessionId={}, type={})", ids.size(), sessionId, type);
    }

    /**
     * 语义检索，支持 type / sessionId 元数据过滤
     */
    @Transactional(readOnly = true)
    public List<Document> searchMemories(String query, String type, String sessionId, int topK) {
        int filterCount = (type != null ? 1 : 0) + (sessionId != null ? 1 : 0);
        if (filterCount > 0) setEfSearch(filterCount);

        SearchRequest.Builder builder = SearchRequest.builder().query(query).topK(topK);

        List<String> filters = new ArrayList<>();
        if (type != null)      filters.add("type == '" + type + "'");
        if (sessionId != null) filters.add("session_id == '" + sessionId + "'");
        if (!filters.isEmpty()) builder.filterExpression(String.join(" && ", filters));

        return vectorStore.similaritySearch(builder.build());
    }

    private void setEfSearch(int filterCount) {
        int ef = filterCount >= 2 ? EF_SEARCH_TWO_FILTERS : EF_SEARCH_ONE_FILTER;
        try {
            jdbcTemplate.execute("SET LOCAL hnsw.ef_search = " + ef);
            log.debug("[efSearch] filterCount={} → hnsw.ef_search={}", filterCount, ef);
        } catch (Exception e) {
            log.warn("[efSearch] SET LOCAL 失败，使用默认值 {}: {}", EF_SEARCH_DEFAULT, e.getMessage());
        }
    }

    private static final int RRF_K = 60;

    /**
     * 混合检索：向量检索 + BM25 全文检索双路召回，RRF 融合排序后返回。
     * 仅用于 type=knowledge 的知识库检索，提升命中率。
     *
     * @param query   检索 query（建议已经过查询重写）
     * @param topK    每路各取 topK 条，融合后最多返回 topK 条
     */
    public List<Document> hybridSearchKnowledge(String query, int topK) {
        // 1. 向量检索
        List<Document> vectorDocs = searchMemories(query, "knowledge", null, topK);

        // 2. BM25 全文检索（PostgreSQL to_tsquery，中文用 simple 词典）
        List<Document> bm25Docs = bm25SearchKnowledge(query, topK);

        // 3. RRF 融合排序：按 rank 累加 1/(RRF_K + rank)
        Map<String, Double> rrfScores = new HashMap<>();
        Map<String, Document> docMap   = new HashMap<>();

        for (int i = 0; i < vectorDocs.size(); i++) {
            Document d = vectorDocs.get(i);
            rrfScores.merge(d.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
            docMap.put(d.getId(), d);          // 向量结果优先（metadata 更完整）
        }
        for (int i = 0; i < bm25Docs.size(); i++) {
            Document d = bm25Docs.get(i);
            rrfScores.merge(d.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
            docMap.putIfAbsent(d.getId(), d);
        }

        // 4. 按 RRF 分数降序，取前 topK
        List<Document> result = rrfScores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(topK)
                .map(e -> docMap.get(e.getKey()))
                .collect(Collectors.toList());

        log.info("[混合检索-RRF] query={} | 向量={} BM25={} 融合后={} | top1_score={}",
                query, vectorDocs.size(), bm25Docs.size(), result.size(),
                result.isEmpty() ? "N/A"
                        : String.format("%.4f", rrfScores.get(result.get(0).getId())));
        return result;
    }

    /**
     * BM25 全文检索：直接查 vector_store 表的 content 列。
     * 使用 PostgreSQL simple 词典（不依赖中文分词扩展）。
     */
    private List<Document> bm25SearchKnowledge(String query, int topK) {
        // 将 query 拆成单词，用 | 连接（OR 语义），兼容中文关键词
        String tsQuery = Arrays.stream(query.split("[\\s，,。.、！!？?]+"))
                .filter(w -> !w.isBlank())
                .map(w -> w.replace("'", "''"))   // 防 SQL 注入
                .collect(Collectors.joining(" | "));

        if (tsQuery.isBlank()) return List.of();

        String sql = """
                SELECT id, content
                FROM vector_store
                WHERE (metadata->>'type') = 'knowledge'
                  AND to_tsvector('simple', content) @@ to_tsquery('simple', ?)
                ORDER BY ts_rank(to_tsvector('simple', content), to_tsquery('simple', ?)) DESC
                LIMIT ?
                """;

        try {
            return jdbcTemplate.query(sql, (rs, i) -> {
                String id = rs.getString("id");
                String content = rs.getString("content");
                return Document.builder().id(id).text(content)
                        .metadata(Map.of("type", "knowledge")).build();
            }, tsQuery, tsQuery, topK);
        } catch (Exception e) {
            log.warn("[BM25] 全文检索失败，跳过: {}", e.getMessage());
            return List.of();
        }
    }

    public List<Document> listDocumentsByType(String sessionId, String type) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, content FROM vector_store WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (sessionId != null) { sql.append(" AND metadata->>'session_id' = ?"); params.add(sessionId); }
        if (type != null)      { sql.append(" AND metadata->>'type' = ?");       params.add(type); }
        sql.append(" ORDER BY id");

        return jdbcTemplate.query(sql.toString(), params.toArray(), (rs, i) -> {
            String id = rs.getString("id");
            String content = rs.getString("content");
            return Document.builder().id(id).text(content).metadata(Map.of()).build();
        });
    }

    // ---- 私有工具方法 ----

    private Document buildDocument(String id, String content, String type, String sessionId) {
        Map<String, Object> meta = new HashMap<>();
        meta.put("type", type);
        if (sessionId != null) meta.put("session_id", sessionId);
        return Document.builder().id(id).text(content).metadata(meta).build();
    }

    private void insertMeta(String id, String sessionId, String type, String content) {
        jdbcTemplate.update(
                "INSERT INTO memory_meta(id, session_id, type, summary, created_at) VALUES (?,?,?,?,?)",
                id, sessionId, type, summary(content), LocalDateTime.now()
        );
    }

    private String summary(String content) {
        return content.length() > 100 ? content.substring(0, 100) + "..." : content;
    }
}

