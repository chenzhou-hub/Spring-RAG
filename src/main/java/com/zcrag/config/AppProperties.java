package com.zcrag.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private Rag rag = new Rag();
    private Upload upload = new Upload();
    private Auth auth = new Auth();
    private Quota quota = new Quota();
    private Chat chat = new Chat();

    @Data
    public static class Rag {
        private int chunkSize = 600;
        private int chunkOverlap = 120;
        private int topK = 5;
        private double similarityThreshold = 0.45;
        private boolean contextualPrefix = true;
        private int neighborExpand = 1;
        private int maxContextTokens = 3000;
    }

    @Data
    public static class Upload {
        private int maxFileMb = 20;
        private String allowedExtensions = "pdf,docx,doc,txt,md";
    }

    @Data
    public static class Auth {
        private boolean devMode = true;
        private int otpTtlSeconds = 300;
        private int otpResendCooldownSeconds = 60;
        private int otpMaxAttempts = 5;
        private int sessionTtlDays = 7;
        private String adminEmails = "admin@example.com";
        private int ipSendPerMinute = 3;
        private int ipSendPerDay = 30;
        private int ipVerifyPerMinute = 10;
        private String allowedOrigins = "";
        private boolean trustProxy = false;
        private boolean turnstileEnabled = false;
        private String turnstileSiteKey = "";
        private String turnstileSecretKey = "";
    }

    @Data
    public static class Quota {
        private int dailyChatLimit = 100;
    }

    @Data
    public static class Chat {
        private int maxConversations = 10;
        private int maxMessagesPerConversation = 20;
        private int sessionTtlDays = 7;
    }
}
