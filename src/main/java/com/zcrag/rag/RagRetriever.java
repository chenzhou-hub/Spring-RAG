package com.zcrag.rag;

import com.zcrag.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Small-to-Big 检索：小块命中后按 doc_id + chunk_index 扩展相邻块，
 * 保证跨块语义完整，并按 token 预算裁剪后拼成带来源标注的上下文。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RagRetriever {

    private final VectorStore vectorStore;
    private final AppProperties appProperties;
    private final TokenCounter tokenCounter;

    public String retrieve(String question) {
        AppProperties.Rag rag = appProperties.getRag();
        int seedK = rag.getTopK();
        int recallK = Math.max(seedK * 4, 20);

        List<Document> recalled = vectorStore.similaritySearch(SearchRequest.builder()
                .query(question)
                .topK(recallK)
                .similarityThreshold(rag.getSimilarityThreshold())
                .build());
        if (recalled.isEmpty()) {
            return "";
        }
        recalled.sort(Comparator.comparingDouble((Document d) -> d.getScore() == null ? 0 : d.getScore()).reversed());
        log.debug("Retrieved {} candidates for: {}", recalled.size(), question);
        for (int i = 0; i < Math.min(seedK, recalled.size()); i++) {
            Document d = recalled.get(i);
            log.debug("  seed[{}] score={} section={} chunk={} text={}", i,
                    d.getScore(), str(d.getMetadata().get("section")),
                    d.getMetadata().get("chunk_index"),
                    (d.getText() == null ? "" : d.getText()).replace("\n", " ").substring(0,
                            Math.min(60, d.getText() == null ? 0 : d.getText().length())));
        }
        List<Document> seeds = recalled.subList(0, Math.min(seedK, recalled.size()));
        int expand = rag.getNeighborExpand();

        Map<String, Document> selected = new LinkedHashMap<>();
        for (Document seed : seeds) {
            selected.putIfAbsent(key(seed), seed);
        }
        // 优先从已召回集合补齐相邻块
        for (Document seed : new ArrayList<>(seeds)) {
            for (Document cand : recalled) {
                if (isNeighbor(seed, cand, expand)) {
                    selected.putIfAbsent(key(cand), cand);
                }
            }
        }
        // 召回集里缺失的邻居，按 doc_id 补查该文档全部块
        Set<String> missingDocs = new HashSet<>();
        for (Document seed : seeds) {
            for (int offset = -expand; offset <= expand; offset++) {
                String k = docId(seed) + ":" + (chunkIndex(seed) + offset);
                if (!selected.containsKey(k)) missingDocs.add(docId(seed));
            }
        }
        for (String docId : missingDocs) {
            if (docId.isEmpty()) continue;
            Filter.Expression filter = new FilterExpressionBuilder().eq("doc_id", docId).build();
            List<Document> docChunks = vectorStore.similaritySearch(SearchRequest.builder()
                    .query(question)
                    .topK(200)
                    .similarityThreshold(0)
                    .filterExpression(filter)
                    .build());
            for (Document seed : seeds) {
                if (!docId.equals(docId(seed))) continue;
                for (Document cand : docChunks) {
                    if (isNeighbor(seed, cand, expand)) {
                        selected.putIfAbsent(key(cand), cand);
                    }
                }
            }
        }

        List<Document> ordered = new ArrayList<>(selected.values());
        ordered.sort(Comparator.<Document, String>comparing(d -> docId(d))
                .thenComparingInt(d -> chunkIndex(d)));

        StringBuilder ctx = new StringBuilder();
        int used = 0;
        int maxTokens = rag.getMaxContextTokens();
        for (Document d : ordered) {
            String section = str(d.getMetadata().get("section"));
            String filename = str(d.getMetadata().get("filename"));
            String header = "— 来源：" + filename + (section.isEmpty() ? "" : " / " + section) + " —\n";
            String body = d.getText() == null ? "" : d.getText();
            int cost = tokenCounter.count(header + body);
            if (used + cost > maxTokens) {
                if (ctx.isEmpty()) {
                    ctx.append(header).append(truncate(body, maxTokens));
                }
                break;
            }
            ctx.append(header).append(body).append("\n\n");
            used += cost;
        }
        return ctx.toString().strip();
    }

    private static boolean isNeighbor(Document a, Document b, int expand) {
        String da = docId(a);
        if (da.isEmpty() || !da.equals(docId(b))) return false;
        int diff = Math.abs(chunkIndex(a) - chunkIndex(b));
        return diff > 0 && diff <= expand;
    }

    private static String key(Document d) {
        return docId(d) + ":" + chunkIndex(d);
    }

    private static String docId(Document d) {
        return str(d.getMetadata().get("doc_id"));
    }

    private static int chunkIndex(Document d) {
        Object v = d.getMetadata().get("chunk_index");
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (Exception e) {
            return -1;
        }
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private String truncate(String text, int maxTokens) {
        String body = text == null ? "" : text;
        while (!body.isEmpty() && tokenCounter.count(body) > maxTokens) {
            body = body.substring(0, body.length() * 9 / 10);
        }
        return body;
    }
}
