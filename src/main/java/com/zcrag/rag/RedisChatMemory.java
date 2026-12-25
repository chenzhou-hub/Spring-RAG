package com.zcrag.rag;

import com.zcrag.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
@SuppressWarnings("removal")
public class RedisChatMemory implements ChatMemory {

    private static final String PREFIX = "chat:conv:";

    private final StringRedisTemplate redis;
    private final AppProperties appProperties;

    @Override
    public void add(String conversationId, List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        String key = PREFIX + conversationId;
        List<String> lines = messages.stream().map(this::toLine).toList();
        redis.opsForList().rightPushAll(key, lines);
        AppProperties.Chat cfg = appProperties.getChat();
        redis.opsForList().trim(key, -(long) cfg.getMaxMessagesPerConversation(), -1);
        redis.expire(key, Duration.ofDays(cfg.getSessionTtlDays()));
    }

    @Override
    public List<Message> get(String conversationId) {
        List<String> lines = redis.opsForList().range(PREFIX + conversationId, 0, -1);
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        return lines.stream().map(this::fromLine).toList();
    }

    @Override
    public void clear(String conversationId) {
        redis.delete(PREFIX + conversationId);
    }

    private String toLine(Message message) {
        String role = message instanceof AssistantMessage ? "assistant"
                : message instanceof SystemMessage ? "system" : "user";
        String content = message.getText() == null ? "" : message.getText();
        return role + ":" + Base64.getEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8));
    }

    private Message fromLine(String line) {
        try {
            int sep = line.indexOf(':');
            String role = line.substring(0, sep);
            String content = new String(Base64.getDecoder().decode(line.substring(sep + 1)), StandardCharsets.UTF_8);
            return switch (role) {
                case "assistant" -> new AssistantMessage(content);
                case "system" -> new SystemMessage(content);
                default -> new UserMessage(content);
            };
        } catch (Exception e) {
            log.warn("Skip corrupt chat message: {}", e.getMessage());
            return new UserMessage("");
        }
    }
}
