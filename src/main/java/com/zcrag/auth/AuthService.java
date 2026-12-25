package com.zcrag.auth;

import com.zcrag.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final String OTP_KEY = "auth:otp:";
    private static final String ATTEMPTS_KEY = "auth:attempts:";
    private static final String COOLDOWN_KEY = "auth:cooldown:";
    private static final String SESSION_KEY = "auth:session:";
    private static final String USER_SESSIONS_KEY = "auth:user-sessions:";

    private final StringRedisTemplate redis;
    private final JavaMailSender mailSender;
    private final AppProperties appProperties;
    private final IpRateLimiter ipRateLimiter;
    private final TurnstileService turnstileService;
    @Value("${spring.mail.username}")
    private String fromAddress;
    private final SecureRandom random = new SecureRandom();

    public void sendCode(String email, String ip, String turnstileToken) {
        String key = email.toLowerCase(Locale.ROOT);
        AppProperties.Auth cfg = appProperties.getAuth();

        ipRateLimiter.check(ip, "send", cfg.getIpSendPerMinute(), Duration.ofMinutes(1));
        ipRateLimiter.check(ip, "send-day", cfg.getIpSendPerDay(), Duration.ofDays(1));
        turnstileService.verify(turnstileToken, ip);

        if (Boolean.TRUE.equals(redis.hasKey(COOLDOWN_KEY + key))) {
            throw new IllegalStateException("发送过于频繁，请 " + cfg.getOtpResendCooldownSeconds() + " 秒后再试");
        }

        String code = String.format("%06d", random.nextInt(1_000_000));
        redis.opsForValue().set(OTP_KEY + key, code, Duration.ofSeconds(cfg.getOtpTtlSeconds()));
        redis.delete(ATTEMPTS_KEY + key);
        redis.opsForValue().set(COOLDOWN_KEY + key, "1", Duration.ofSeconds(cfg.getOtpResendCooldownSeconds()));

        if (cfg.isDevMode()) {
            log.info("[DEV MODE] 邮箱 {} 的验证码为: {}", key, code);
        } else {
            SimpleMailMessage msg = new SimpleMailMessage();
            msg.setFrom(fromAddress);
            msg.setTo(key);
            msg.setSubject("zc-rag 登录验证码");
            msg.setText("您的登录验证码是：" + code + "\n\n" + cfg.getOtpTtlSeconds() / 60 + " 分钟内有效，请勿泄露给他人。");
            mailSender.send(msg);
        }
    }

    public AuthUser verifyCode(String email, String code, String ip) {
        String key = email.toLowerCase(Locale.ROOT);
        AppProperties.Auth cfg = appProperties.getAuth();

        ipRateLimiter.check(ip, "verify", cfg.getIpVerifyPerMinute(), Duration.ofMinutes(1));

        String stored = redis.opsForValue().get(OTP_KEY + key);
        if (stored == null) {
            throw new IllegalArgumentException("验证码已过期，请重新获取");
        }

        String attemptsStr = redis.opsForValue().get(ATTEMPTS_KEY + key);
        int attempts = attemptsStr == null ? 0 : Integer.parseInt(attemptsStr);
        if (attempts >= cfg.getOtpMaxAttempts()) {
            redis.delete(OTP_KEY + key);
            redis.delete(ATTEMPTS_KEY + key);
            throw new IllegalStateException("错误次数过多，请重新获取验证码");
        }

        if (!stored.equals(code)) {
            redis.opsForValue().set(ATTEMPTS_KEY + key, String.valueOf(attempts + 1),
                    Duration.ofSeconds(cfg.getOtpTtlSeconds()));
            throw new IllegalArgumentException("验证码不正确");
        }

        redis.delete(OTP_KEY + key);
        redis.delete(ATTEMPTS_KEY + key);
        return createSession(key);
    }

    private AuthUser createSession(String email) {
        String token = UUID.randomUUID().toString().replace("-", "");
        boolean admin = isAdmin(email);
        String role = admin ? "ROLE_ADMIN" : "ROLE_USER";
        Duration ttl = Duration.ofDays(appProperties.getAuth().getSessionTtlDays());

        redis.opsForValue().set(SESSION_KEY + token, email + "|" + role, ttl);
        redis.opsForSet().add(USER_SESSIONS_KEY + email, token);
        redis.expire(USER_SESSIONS_KEY + email, ttl);
        log.info("User logged in: {} role={}", email, role);
        return new AuthUser(email, role, token);
    }

    public void logout(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        String raw = redis.opsForValue().get(SESSION_KEY + token);
        if (raw != null) {
            String email = raw.split("\\|", 2)[0];
            redis.opsForSet().remove(USER_SESSIONS_KEY + email, token);
        }
        redis.delete(SESSION_KEY + token);
    }

    public AuthUser resolveSession(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String raw = redis.opsForValue().get(SESSION_KEY + token);
        if (raw == null) {
            return null;
        }
        String[] parts = raw.split("\\|", 2);
        return new AuthUser(parts[0], parts[1], token);
    }

    public boolean isDevMode() {
        return appProperties.getAuth().isDevMode();
    }

    public boolean isAdmin(String email) {
        Set<String> admins = Arrays.stream(appProperties.getAuth().getAdminEmails().split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        return admins.contains(email);
    }
}
