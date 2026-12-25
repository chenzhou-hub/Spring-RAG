package com.zcrag.document;

import com.zcrag.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentService {

    private final VectorStore vectorStore;
    private final DocumentMetaRepository metaRepository;
    private final StructuredDocumentSplitter splitter;
    private final AppProperties appProperties;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> ingest(MultipartFile file, String description) throws IOException {
        String originalName = file.getOriginalFilename() == null ? "unnamed" : file.getOriginalFilename();
        int dot = originalName.lastIndexOf('.');
        String ext = dot >= 0 ? originalName.substring(dot + 1).toLowerCase() : "";
        List<String> allowed = List.of(appProperties.getUpload().getAllowedExtensions().split(","));
        if (!allowed.contains(ext)) {
            throw new IllegalArgumentException("不支持的文件类型: " + ext);
        }
        long maxBytes = appProperties.getUpload().getMaxFileMb() * 1024L * 1024L;
        if (file.getSize() > maxBytes) {
            throw new IllegalArgumentException("文件超过大小限制");
        }

        byte[] bytes = file.getBytes();
        String sha256 = sha256Hex(bytes);
        Optional<DocumentMeta> existing = metaRepository.findBySha256(sha256);
        if (existing.isPresent()) {
            log.info("Duplicate upload skipped: filename={} docId={}", originalName, existing.get().docId());
            return Map.of("docId", existing.get().docId(), "chunks", existing.get().chunkCount(), "dedup", true);
        }

        Resource resource = new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return originalName;
            }
        };
        List<Document> parsed = new TikaDocumentReader(resource).get();
        parsed.forEach(doc -> {
            doc.getMetadata().put("doc_id", sha256);
            doc.getMetadata().put("filename", originalName);
            if (description != null && !description.isBlank()) {
                doc.getMetadata().put("description", description);
            }
        });
        List<Document> chunks = splitter.apply(parsed);
        vectorStore.add(chunks);
        metaRepository.insert(new DocumentMeta(sha256, originalName, description, sha256, chunks.size(), null));
        log.info("Ingested file={} docId={} chunks={}", originalName, sha256, chunks.size());
        return Map.of("docId", sha256, "chunks", chunks.size(), "dedup", false);
    }

    @Transactional(rollbackFor = Exception.class)
    public int delete(String docId) {
        Filter.Expression filter = new FilterExpressionBuilder().eq("doc_id", docId).build();
        vectorStore.delete(filter);
        int deleted = metaRepository.deleteByDocId(docId);
        log.info("Deleted document docId={} metaRows={}", docId, deleted);
        return deleted;
    }

    public List<DocumentMeta> list() {
        return metaRepository.findAll();
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
