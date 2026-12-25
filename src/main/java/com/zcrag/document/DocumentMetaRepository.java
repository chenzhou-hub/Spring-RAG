package com.zcrag.document;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class DocumentMetaRepository {

    private final JdbcTemplate jdbcTemplate;

    private static final RowMapper<DocumentMeta> MAPPER = (rs, rowNum) -> new DocumentMeta(
            rs.getString("doc_id"),
            rs.getString("filename"),
            rs.getString("description"),
            rs.getString("sha256"),
            rs.getInt("chunk_count"),
            toLocalDateTime(rs.getTimestamp("created_at"))
    );

    private static java.time.LocalDateTime toLocalDateTime(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }

    public Optional<DocumentMeta> findBySha256(String sha256) {
        List<DocumentMeta> rows = jdbcTemplate.query(
                "SELECT doc_id, filename, description, sha256, chunk_count, created_at FROM rag_document WHERE sha256 = ?",
                MAPPER, sha256);
        return rows.stream().findFirst();
    }

    public List<DocumentMeta> findAll() {
        return jdbcTemplate.query(
                "SELECT doc_id, filename, description, sha256, chunk_count, created_at FROM rag_document ORDER BY created_at DESC",
                MAPPER);
    }

    public void insert(DocumentMeta meta) {
        jdbcTemplate.update(
                "INSERT INTO rag_document (doc_id, filename, description, sha256, chunk_count) VALUES (?, ?, ?, ?, ?)",
                meta.docId(), meta.filename(), meta.description(), meta.sha256(), meta.chunkCount());
    }

    public int deleteByDocId(String docId) {
        return jdbcTemplate.update("DELETE FROM rag_document WHERE doc_id = ?", docId);
    }
}
