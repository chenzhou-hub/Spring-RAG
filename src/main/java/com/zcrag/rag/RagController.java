package com.zcrag.rag;

import com.zcrag.model.dto.ApiResponse;
import com.zcrag.model.dto.ChatRequest;
import com.zcrag.model.dto.ChatResponse;
import com.zcrag.model.dto.ConversationMessage;
import com.zcrag.model.dto.ConversationSummary;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class RagController {

    private final RagService ragService;
    private final ConversationService conversationService;

    @PostMapping("/chat")
    public ApiResponse<ChatResponse> chat(@Valid @RequestBody ChatRequest request, Authentication auth) {
        String email = auth.getName();
        String sessionId = conversationService.resolveForChat(email, request.sessionId());
        return ApiResponse.ok(ragService.chat(email, sessionId, request.question()));
    }

    @GetMapping("/conversations")
    public ApiResponse<List<ConversationSummary>> conversations(Authentication auth) {
        return ApiResponse.ok(conversationService.list(auth.getName()));
    }

    @PostMapping("/conversations")
    public ApiResponse<ConversationSummary> newConversation(Authentication auth) {
        return ApiResponse.ok(conversationService.create(auth.getName()));
    }

    @GetMapping("/conversations/{sessionId}/messages")
    public ApiResponse<List<ConversationMessage>> messages(@PathVariable String sessionId, Authentication auth) {
        return ApiResponse.ok(conversationService.messages(auth.getName(), sessionId));
    }

    @DeleteMapping("/conversations/{sessionId}")
    public ApiResponse<Void> deleteConversation(@PathVariable String sessionId, Authentication auth) {
        conversationService.delete(auth.getName(), sessionId);
        return ApiResponse.ok(null);
    }
}
