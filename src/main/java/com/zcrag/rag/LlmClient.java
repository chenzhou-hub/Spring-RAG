package com.zcrag.rag;

import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class LlmClient {

    private static final String SYSTEM_PROMPT = """
            你是私有知识库问答助手。请只依据下面「参考资料」回答用户问题：
            1. 参考资料中包含来源文档与章节，回答时尽量在关键结论后注明来源，如（来源：文件名 / 章节）。
            2. 若参考资料中没有足够依据，请明确说明「知识库中未找到相关内容」，不要编造或使用自身先验知识猜测。
            3. 结合对话历史理解指代（如「它」「上面」），但回答本身仍以参考资料为准。
            4. 用简洁清晰的中文作答。
            """;

    private final ChatClient.Builder chatClientBuilder;
    private final RagRetriever retriever;
    private final RedisChatMemory chatMemory;

    @SentinelResource(value = "llmCall", blockHandler = "onLlmBlocked", fallback = "onLlmFallback")
    public String generate(String question, String conversationId) {
        String context = retriever.retrieve(question);
        List<Message> history = chatMemory.get(conversationId);

        String userPrompt = context.isEmpty()
                ? "用户问题：" + question
                : "【参考资料】\n" + context + "\n【用户问题】\n" + question;

        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(SYSTEM_PROMPT));
        messages.addAll(history);
        messages.add(new UserMessage(userPrompt));

        String answer = chatClientBuilder.build()
                .prompt()
                .messages(messages)
                .call()
                .content();

        chatMemory.add(conversationId,
                List.of(new UserMessage(question), new AssistantMessage(answer == null ? "" : answer)));
        return answer;
    }

    public String onLlmBlocked(String question, String conversationId, BlockException ex) {
        log.warn("LLM blocked by Sentinel: {}", ex.getClass().getSimpleName());
        return "当前问答服务繁忙，请稍后再试。";
    }

    public String onLlmFallback(String question, String conversationId, Throwable ex) {
        log.error("LLM call failed, degraded", ex);
        return "知识库服务暂时不可用，请稍后再试。";
    }
}
