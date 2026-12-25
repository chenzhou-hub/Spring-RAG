package com.zcrag.auth;

import com.zcrag.config.AppProperties;
import com.zcrag.model.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final DailyQuotaService quotaService;
    private final IpRateLimiter ipRateLimiter;
    private final AppProperties appProperties;

    public record SendCodeRequest(
            @NotBlank @Email(message = "邮箱格式不正确") String email,
            String turnstileToken) {
    }

    public record VerifyCodeRequest(
            @NotBlank @Email(message = "邮箱格式不正确") String email,
            @NotBlank @Size(min = 6, max = 6, message = "验证码为 6 位") String code) {
    }

    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> config() {
        AppProperties.Auth cfg = appProperties.getAuth();
        return ApiResponse.ok(Map.of(
                "turnstileEnabled", cfg.isTurnstileEnabled(),
                "turnstileSiteKey", cfg.getTurnstileSiteKey(),
                "devMode", cfg.isDevMode()));
    }

    @PostMapping("/send-code")
    public ApiResponse<Void> sendCode(@Valid @RequestBody SendCodeRequest req, HttpServletRequest request) {
        authService.sendCode(req.email(), ipRateLimiter.clientIp(request), req.turnstileToken());
        return ApiResponse.ok(null);
    }

    @PostMapping("/verify-code")
    public ResponseEntity<ApiResponse<Map<String, Object>>> verifyCode(
            @Valid @RequestBody VerifyCodeRequest req, HttpServletRequest request) {
        AuthUser user = authService.verifyCode(req.email(), req.code(), ipRateLimiter.clientIp(request));
        ResponseCookie cookie = ResponseCookie.from(SessionAuthFilter.SESSION_COOKIE, user.token())
                .httpOnly(true)
                .secure(!authService.isDevMode())
                .sameSite("Lax")
                .path("/")
                .maxAge(java.time.Duration.ofDays(7))
                .build();
        ApiResponse<Map<String, Object>> body = ApiResponse.ok(Map.of(
                "email", user.email(),
                "role", user.role(),
                "unlimitedQuota", quotaService.isUnlimited(user.email()),
                "quotaLimit", quotaService.limit(),
                "quotaRemaining", quotaService.remaining(user.email())));
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString()).body(body);
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(HttpServletRequest request) {
        authService.logout(SessionAuthFilter.readCookie(request, SessionAuthFilter.SESSION_COOKIE));
        ResponseCookie cookie = ResponseCookie.from(SessionAuthFilter.SESSION_COOKIE, "")
                .httpOnly(true).secure(!authService.isDevMode()).sameSite("Lax").path("/").maxAge(0).build();
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(ApiResponse.ok(null));
    }

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<Map<String, Object>>> me(HttpServletRequest request) {
        AuthUser user = authService.resolveSession(
                SessionAuthFilter.readCookie(request, SessionAuthFilter.SESSION_COOKIE));
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResponse.error(401, "未登录"));
        }
        return ResponseEntity.ok(ApiResponse.ok(Map.of(
                "email", user.email(),
                "role", user.role(),
                "unlimitedQuota", quotaService.isUnlimited(user.email()),
                "quotaLimit", quotaService.limit(),
                "quotaUsed", quotaService.used(user.email()),
                "quotaRemaining", quotaService.remaining(user.email()))));
    }
}
