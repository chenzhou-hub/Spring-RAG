package com.zcrag.rag;

import com.zcrag.config.AppProperties;
import com.zcrag.model.dto.ConversationMessage;
import com.zcrag.model.dto.ConversationSummary;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class ConversationService {

    private static final String INDEX_KEY = "chat:idx:";
    private static final String TITLE_KEY = "chat:title:";
    private static final String DEFAULT_TITLE = "新对话";
    private static final Pattern SESSION_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    private final StringRedisTemplate redis;
    private final RedisChatMemory chatMemory;
    private final AppProperties appProperties;

    public String conversationId(String email, String sessionId) {
        return normalize(email) + ":" + sessionId;
    }

    public List<ConversationSummary> list(String email) {
        String owner = normalize(email);
        String idx = INDEX_KEY + owner;
        Set<String> ids = redis.opsForZSet().reverseRange(idx, 0, appProperties.getChat().getMaxConversations() - 1);
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<ConversationSummary> result = new ArrayList<>();
        for (String id : ids) {
            Double score = redis.opsForZSet().score(idx, id);
            String title = redis.opsForValue().get(TITLE_KEY + owner + ":" + id);
            if (title == null) {
                title = titleFromMessages(owner, id);
            }
            result.add(new ConversationSummary(id, title, score == null ? 0L : score.longValue()));
        }
        return result;
    }

    public ConversationSummary create(String email) {
        String owner = normalize(email);
        String id = UUID.randomUUID().toString().replace("-", "");
        long now = System.currentTimeMillis();
        Duration ttl = ttl();
        String idx = INDEX_KEY + owner;
        redis.opsForZSet().add(idx, id, now);
        redis.expire(idx, ttl);
        redis.opsForValue().set(TITLE_KEY + owner + ":" + id, DEFAULT_TITLE, ttl);
        evictOverflow(owner);
        return new ConversationSummary(id, DEFAULT_TITLE, now);
    }

    public String resolveForChat(String email, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return create(email).id();
        }
        touch(email, sessionId);
        return sessionId;
    }

    public void touch(String email, String sessionId) {
        validateSessionId(sessionId);
        String owner = normalize(email);
        String idx = INDEX_KEY + owner;
        if (redis.opsForZSet().score(idx, sessionId) == null) {
            throw new IllegalArgumentException("会话不存在或已过期");
        }
        redis.opsForZSet().add(idx, sessionId, System.currentTimeMillis());
        Duration ttl = ttl();
        redis.expire(idx, ttl);
        redis.expire(TITLE_KEY + owner + ":" + sessionId, ttl);
    }

    public void updateTitleIfDefault(String email, String sessionId, String question) {
        validateSessionId(sessionId);
        String owner = normalize(email);
        String key = TITLE_KEY + owner + ":" + sessionId;
        String current = redis.opsForValue().get(key);
        if (DEFAULT_TITLE.equals(current)) {
            redis.opsForValue().set(key, shorten(question), ttl());
        }
    }

    public List<ConversationMessage> messages(String email, String sessionId) {
        touch(email, sessionId);
        List<Message> history = chatMemory.get(conversationId(email, sessionId));
        List<ConversationMessage> result = new ArrayList<>(history.size());
        for (Message m : history) {
            String role = m instanceof org.springframework.ai.chat.messages.AssistantMessage ? "assistant" : "user";
            result.add(new ConversationMessage(role, m.getText() == null ? "" : m.getText()));
        }
        return result;
    }

    public void delete(String email, String sessionId) {
        validateSessionId(sessionId);
        String owner = normalize(email);
        String idx = INDEX_KEY + owner;
        if (redis.opsForZSet().score(idx, sessionId) == null) {
            throw new IllegalArgumentException("会话不存在或已过期");
        }
        redis.opsForZSet().remove(idx, sessionId);
        redis.delete(TITLE_KEY + owner + ":" + sessionId);
        chatMemory.clear(conversationId(owner, sessionId));
    }

    private void evictOverflow(String owner) {
        int max = appProperties.getChat().getMaxConversations();
        String idx = INDEX_KEY + owner;
        Long size = redis.opsForZSet().zCard(idx);
        if (size == null || size <= max) {
            return;
        }
        Set<String> oldest = redis.opsForZSet().range(idx, 0, size - max - 1);
        if (oldest == null) {
            return;
        }
        for (String id : oldest) {
            redis.opsForZSet().remove(idx, id);
            redis.delete(TITLE_KEY + owner + ":" + id);
            chatMemory.clear(owner + ":" + id);
        }
    }

    private String titleFromMessages(String owner, String sessionId) {
        for (Message m : chatMemory.get(owner + ":" + sessionId)) {
            if (!(m instanceof org.springframework.ai.chat.messages.AssistantMessage) && m.getText() != null) {
                return shorten(m.getText());
            }
        }
        return DEFAULT_TITLE;
    }

    private static String shorten(String text) {
        String clean = text.replaceAll("\\s+", " ").trim();
        return clean.length() <= 28 ? clean : clean.substring(0, 28) + "…";
    }

    private static void validateSessionId(String sessionId) {
        if (sessionId == null || !SESSION_ID_PATTERN.matcher(sessionId).matches()) {
            throw new IllegalArgumentException("会话 ID 不合法");
        }
    }

    private static String normalize(String email) {
        return email.toLowerCase(Locale.ROOT);
    }

    private Duration ttl() {
        return Duration.ofDays(appProperties.getChat().getSessionTtlDays());
    }
}
