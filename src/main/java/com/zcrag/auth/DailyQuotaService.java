package com.zcrag.auth;

import com.zcrag.config.AppProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

@Service
@RequiredArgsConstructor
public class DailyQuotaService {

    private static final String QUOTA_KEY = "auth:quota:";

    private final StringRedisTemplate redis;
    private final AppProperties appProperties;
    private final AuthService authService;

    public boolean isUnlimited(String email) {
        return authService.isAdmin(email);
    }

    public int used(String email) {
        if (isUnlimited(email)) {
            return 0;
        }
        String val = redis.opsForValue().get(key(email));
        return val == null ? 0 : Integer.parseInt(val);
    }

    public int limit() {
        return appProperties.getQuota().getDailyChatLimit();
    }

    public int remaining(String email) {
        if (isUnlimited(email)) {
            return Integer.MAX_VALUE;
        }
        return Math.max(0, limit() - used(email));
    }

    /** 消费一次配额，返回是否允许。管理员不限，其余超限额返回 false。 */
    public boolean consume(String email) {
        if (isUnlimited(email)) {
            return true;
        }
        String key = key(email);
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            long secondsUntilMidnight = Duration.between(LocalDateTime.now(),
                    LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.MIDNIGHT)).getSeconds();
            redis.expire(key, Duration.ofSeconds(secondsUntilMidnight + 1));
        }
        return count != null && count <= limit();
    }

    private String key(String email) {
        return QUOTA_KEY + email.toLowerCase() + ":" + LocalDate.now();
    }
}
