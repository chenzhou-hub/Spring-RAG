package com.zcrag.document;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.IntArrayList;
import com.zcrag.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.DocumentTransformer;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 结构感知切分：先还原标题层级 / 表格 / 列表 / 句子等语义单元，
 * 再按 token 预算组装 chunk，附带标题路径前缀与章节元数据。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StructuredDocumentSplitter implements DocumentTransformer {

    private static final Pattern MD_HEADING = Pattern.compile("^\\s{0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern CN_CHAPTER = Pattern.compile("^\\s*第[一二三四五六七八九十百千\\d]+[章节篇部分卷]\\s*.*$");
    private static final Pattern CN_NUM_HEADING = Pattern.compile("^\\s*[一二三四五六七八九十]+、\\s*\\S.{0,40}$");
    private static final Pattern DECIMAL_HEADING = Pattern.compile("^\\s*(\\d+(?:\\.\\d+)+)[.、\\s]?\\s*\\S.{0,40}$");
    private static final Pattern LIST_ITEM = Pattern.compile("^\\s*(?:[-*•·]|\\d+[.)、]|[（(]\\d+[)）])\\s+.*$");
    private static final Pattern TABLE_ROW = Pattern.compile("^\\s*\\|.*\\|\\s*$");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[。！？!?；;])");

    private final AppProperties appProperties;
    private final Encoding encoding = Encodings.newDefaultEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);

    @Override
    public List<Document> apply(List<Document> documents) {
        List<Document> result = new ArrayList<>();
        for (Document doc : documents) {
            result.addAll(splitOne(doc));
        }
        return result;
    }

    private List<Document> splitOne(Document doc) {
        String text = doc.getText() == null ? "" : doc.getText();
        Map<String, Object> base = new HashMap<>(doc.getMetadata());
        String filename = String.valueOf(base.getOrDefault("filename", "document"));
        String docId = String.valueOf(base.getOrDefault("doc_id", ""));
        AppProperties.Rag rag = appProperties.getRag();

        List<Unit> units = parseUnits(text);
        List<Section> sections = groupBySection(units);
        List<Document> chunks = new ArrayList<>();

        for (Section section : sections) {
            String prefix = rag.isContextualPrefix()
                    ? "【文档：" + filename + (section.path.isEmpty() ? "" : "｜章节：" + section.path) + "】\n"
                    : "";
            int budget = Math.max(80, rag.getChunkSize() - encoding.countTokens(prefix));
            assemble(section.units, prefix, budget, rag.getChunkOverlap(), base, filename, docId, chunks);
        }

        int total = chunks.size();
        for (int i = 0; i < total; i++) {
            chunks.get(i).getMetadata().put("chunk_index", i);
            chunks.get(i).getMetadata().put("total_chunks", total);
        }
        log.info("Split doc={} docId={} sections={} chunks={}", filename, docId, sections.size(), total);
        return chunks;
    }

    private void assemble(List<Unit> units, String prefix, int budget, int overlap,
                          Map<String, Object> base, String filename, String docId, List<Document> out) {
        List<Unit> buf = new ArrayList<>();
        int bufTokens = 0;

        for (Unit unit : units) {
            int uTokens = encoding.countTokens(unit.text);
            if (uTokens > budget) {
                if (!buf.isEmpty()) {
                    out.add(toDocument(join(buf), prefix, base, filename, docId, unit.section));
                    buf.clear();
                    bufTokens = 0;
                }
                splitOversize(unit, prefix, budget, overlap, base, filename, docId, out);
                continue;
            }
            if (bufTokens + uTokens > budget && !buf.isEmpty()) {
                out.add(toDocument(join(buf), prefix, base, filename, docId, buf.get(0).section));
                List<Unit> tail = overlapTail(buf, overlap, budget);
                buf = new ArrayList<>(tail);
                bufTokens = tail.stream().mapToInt(u -> encoding.countTokens(u.text)).sum();
            }
            buf.add(unit);
            bufTokens += uTokens;
        }
        if (!buf.isEmpty()) {
            out.add(toDocument(join(buf), prefix, base, filename, docId, buf.get(0).section));
        }
    }

    private void splitOversize(Unit unit, String prefix, int budget, int overlap,
                               Map<String, Object> base, String filename, String docId, List<Document> out) {
        int[] tokens = encoding.encode(unit.text).toArray();
        int step = Math.max(1, budget - overlap);
        int start = 0;
        while (start < tokens.length) {
            int end = Math.min(start + budget, tokens.length);
            IntArrayList slice = new IntArrayList(end - start);
            for (int i = start; i < end; i++) slice.add(tokens[i]);
            String piece = encoding.decode(slice);
            out.add(toDocument(piece, prefix, base, filename, docId, unit.section));
            if (end == tokens.length) break;
            start = Math.min(start + step, end);
        }
    }

    private List<Unit> overlapTail(List<Unit> buf, int overlap, int budget) {
        if (overlap <= 0 || buf.size() < 2) return List.of();
        List<Unit> tail = new ArrayList<>();
        int tokens = 0;
        for (int i = buf.size() - 1; i >= 1; i--) {
            Unit u = buf.get(i);
            int t = encoding.countTokens(u.text);
            if (tokens + t > Math.min(overlap, budget / 2)) break;
            tail.add(0, u);
            tokens += t;
        }
        return tail;
    }

    private Document toDocument(String body, String prefix, Map<String, Object> base,
                                String filename, String docId, String section) {
        Map<String, Object> meta = new HashMap<>(base);
        meta.put("section", section == null ? "" : section);
        meta.put("filename", filename);
        meta.put("doc_id", docId);
        return Document.builder()
                .text(prefix + body)
                .metadata(meta)
                .build();
    }

    private static String join(List<Unit> units) {
        StringBuilder sb = new StringBuilder();
        for (Unit u : units) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(u.text);
        }
        return sb.toString();
    }

    private List<Unit> parseUnits(String text) {
        List<Unit> units = new ArrayList<>();
        Deque<Heading> stack = new ArrayDeque<>();
        StringBuilder para = new StringBuilder();
        String paraSection = "";
        List<String> table = new ArrayList<>();
        String tableSection = "";

        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty()) {
                flushPara(units, para, paraSection);
                flushTable(units, table, tableSection);
                continue;
            }
            if (TABLE_ROW.matcher(line).matches()) {
                flushPara(units, para, paraSection);
                if (table.isEmpty()) tableSection = currentPath(stack);
                table.add(line);
                continue;
            }
            flushTable(units, table, tableSection);

            Heading h = detectHeading(line);
            if (h != null) {
                flushPara(units, para, paraSection);
                while (!stack.isEmpty() && stack.peek().level >= h.level) stack.pop();
                stack.push(h);
                continue;
            }
            if (LIST_ITEM.matcher(line).matches()) {
                flushPara(units, para, paraSection);
                units.add(new Unit(line, currentPath(stack), true));
                continue;
            }
            if (para.length() == 0) paraSection = currentPath(stack);
            if (para.length() > 0) para.append(' ');
            para.append(line);
        }
        flushPara(units, para, paraSection);
        flushTable(units, table, tableSection);
        return units;
    }

    private void flushPara(List<Unit> units, StringBuilder para, String section) {
        if (para.length() == 0) return;
        String content = para.toString().strip();
        para.setLength(0);
        if (content.isEmpty()) return;
        for (String sentence : SENTENCE_END.split(content)) {
            String s = sentence.strip();
            if (!s.isEmpty()) units.add(new Unit(s, section, false));
        }
    }

    private void flushTable(List<Unit> units, List<String> table, String section) {
        if (table.isEmpty()) return;
        units.add(new Unit(String.join("\n", table), section, true));
        table.clear();
    }

    private Heading detectHeading(String line) {
        Matcher md = MD_HEADING.matcher(line);
        if (md.matches()) return new Heading(md.group(1).length(), md.group(2).strip());
        if (CN_CHAPTER.matcher(line).matches()) return new Heading(1, line);
        if (CN_NUM_HEADING.matcher(line).matches()) return new Heading(2, line);
        Matcher dec = DECIMAL_HEADING.matcher(line);
        if (dec.matches()) {
            int level = dec.group(1).split("\\.").length + 1;
            return new Heading(Math.min(level, 6), line);
        }
        return null;
    }

    private static String currentPath(Deque<Heading> stack) {
        List<String> titles = new ArrayList<>();
        for (Heading h : stack) titles.add(0, h.title);
        return String.join(" > ", titles);
    }

    private record Heading(int level, String title) {
    }

    private record Unit(String text, String section, boolean atomic) {
    }

    private record Section(String path, List<Unit> units) {
    }

    private List<Section> groupBySection(List<Unit> units) {
        List<Section> sections = new ArrayList<>();
        String current = null;
        List<Unit> buf = new ArrayList<>();
        for (Unit u : units) {
            String path = u.section == null ? "" : u.section;
            if (current == null) current = path;
            if (!current.equals(path)) {
                sections.add(new Section(current, buf));
                buf = new ArrayList<>();
                current = path;
            }
            buf.add(u);
        }
        if (!buf.isEmpty()) sections.add(new Section(current == null ? "" : current, buf));
        return sections;
    }
}
