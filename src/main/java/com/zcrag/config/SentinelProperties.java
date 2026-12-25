package com.zcrag.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@Data
@ConfigurationProperties(prefix = "app.sentinel")
public class SentinelProperties {

    private List<FlowRuleProps> flowRules = new ArrayList<>();
    private List<DegradeRuleProps> degradeRules = new ArrayList<>();
    private List<ParamFlowRuleProps> paramFlowRules = new ArrayList<>();

    @Data
    public static class FlowRuleProps {
        private String resource;
        private String limitApp = "default";
        private int grade = 1;
        private double count;
        private int strategy = 0;
        private int controlBehavior = 0;
    }

    @Data
    public static class DegradeRuleProps {
        private String resource;
        private int grade = 0;
        private double count;
        private int timeWindow = 30;
        private double slowRatioThreshold = 0.5;
        private int minRequestAmount = 5;
        private int statIntervalMs = 60000;
    }

    @Data
    public static class ParamFlowRuleProps {
        private String resource;
        private int paramIdx = 0;
        private int grade = 1;
        private double count;
        private int durationInSec = 60;
    }
}
