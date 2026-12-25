package com.zcrag.rag;

import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.zcrag.auth.DailyQuotaService;
import com.zcrag.auth.QuotaExceededException;
import com.zcrag.model.dto.ChatResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class RagService {

    private final LlmClient llmClient;
    private final DailyQuotaService quotaService;
    private final ConversationService conversationService;

    @SentinelResource(value = "chatByUser", blockHandler = "onChatBlocked")
    public ChatResponse chat(String userId, String sessionId, String question) {
        if (!quotaService.consume(userId)) {
            throw new QuotaExceededException("今日提问次数已用完，请明天再来");
        }
        String answer = llmClient.generate(question, conversationService.conversationId(userId, sessionId));
        conversationService.updateTitleIfDefault(userId, sessionId, question);
        return new ChatResponse(answer, userId, sessionId);
    }

    public ChatResponse onChatBlocked(String userId, String sessionId, String question, BlockException ex) {
        log.warn("User {} throttled by Sentinel: {}", userId, ex.getClass().getSimpleName());
        return new ChatResponse("提问太频繁了，请稍后再试。", userId, sessionId);
    }
}
