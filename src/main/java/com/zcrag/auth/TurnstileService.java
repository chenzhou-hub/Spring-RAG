package com.zcrag.auth;

import com.zcrag.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class TurnstileService {

    private static final String VERIFY_URL = "https://challenges.cloudflare.com/turnstile/v0/siteverify";
    private final AppProperties appProperties;
    private final RestClient restClient = RestClient.create();

    public void verify(String token, String ip) {
        AppProperties.Auth cfg = appProperties.getAuth();
        if (!cfg.isTurnstileEnabled()) {
            return;
        }
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("请先完成人机验证");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("secret", cfg.getTurnstileSecretKey());
        form.add("response", token);
        if (ip != null && !ip.isBlank()) {
            form.add("remoteip", ip);
        }
        try {
            Map<?, ?> body = restClient.post().uri(VERIFY_URL)
                    .contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(Map.class);
            boolean success = body != null && Boolean.TRUE.equals(body.get("success"));
            if (!success) {
                log.warn("Turnstile verification failed: {}", body);
                throw new IllegalStateException("人机验证未通过，请重试");
            }
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            log.error("Turnstile request error", e);
            throw new IllegalStateException("人机验证服务暂不可用，请稍后重试");
        }
    }
}
