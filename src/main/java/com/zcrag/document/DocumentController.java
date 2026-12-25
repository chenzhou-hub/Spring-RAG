package com.zcrag.document;

import com.zcrag.model.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/documents")
@RequiredArgsConstructor
public class DocumentController {

    private final DocumentService documentService;

    @PostMapping("/upload")
    public ApiResponse<Map<String, Object>> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "description", required = false) String description) throws IOException {
        return ApiResponse.ok(documentService.ingest(file, description));
    }

    @GetMapping
    public ApiResponse<List<DocumentMeta>> list() {
        return ApiResponse.ok(documentService.list());
    }

    @DeleteMapping("/{docId}")
    public ApiResponse<Map<String, Object>> delete(@PathVariable String docId) {
        int deleted = documentService.delete(docId);
        return ApiResponse.ok(Map.of("deleted", deleted));
    }
}
