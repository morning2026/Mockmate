package com.interview.service;

import com.interview.model.MemoryMeta;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryService {

    private final VectorStore vectorStore;
    private final JdbcTemplate jdbcTemplate;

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
    public List<Document> searchMemories(String query, String type, String sessionId, int topK) {
        SearchRequest.Builder builder = SearchRequest.builder().query(query).topK(topK);

        List<String> filters = new ArrayList<>();
        if (type != null)      filters.add("type == '" + type + "'");
        if (sessionId != null) filters.add("session_id == '" + sessionId + "'");
        if (!filters.isEmpty()) builder.filterExpression(String.join(" && ", filters));

        return vectorStore.similaritySearch(builder.build());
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
