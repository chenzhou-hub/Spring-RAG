package com.zcrag.auth;

import com.zcrag.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;

@Component
@RequiredArgsConstructor
public class IpRateLimiter {

    private static final String KEY_PREFIX = "auth:ip:";

    private final StringRedisTemplate redis;
    private final AppProperties appProperties;

    public void check(HttpServletRequest request, String scope, int limit, Duration window) {
        check(clientIp(request), scope, limit, window);
    }

    public void check(String ip, String scope, int limit, Duration window) {
        String key = KEY_PREFIX + scope + ":" + ip + ":" + window.toSeconds();
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, window);
        }
        if (count != null && count > limit) {
            throw new IllegalStateException("操作过于频繁，请稍后再试");
        }
    }

    public String clientIp(HttpServletRequest request) {
        if (appProperties.getAuth().isTrustProxy()) {
            String xff = request.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                return xff.split(",")[0].trim();
            }
            String realIp = request.getHeader("X-Real-IP");
            if (realIp != null && !realIp.isBlank()) {
                return realIp.trim();
            }
        }
        String ip = request.getRemoteAddr();
        return ip == null ? "unknown" : ip.toLowerCase(Locale.ROOT);
    }
}
