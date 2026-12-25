package com.zcrag.config;

import com.alibaba.csp.sentinel.adapter.spring.webmvc_v6x.SentinelWebInterceptor;
import com.alibaba.csp.sentinel.adapter.spring.webmvc_v6x.callback.BlockExceptionHandler;
import com.alibaba.csp.sentinel.adapter.spring.webmvc_v6x.config.SentinelWebMvcConfig;
import com.alibaba.csp.sentinel.annotation.aspectj.SentinelResourceAspect;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRule;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.param.ParamFlowRule;
import com.alibaba.csp.sentinel.slots.block.flow.param.ParamFlowRuleManager;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;
import java.util.Map;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class SentinelConfig implements WebMvcConfigurer {

    private final SentinelProperties properties;
    private final ObjectMapper objectMapper;

    @Bean
    public SentinelResourceAspect sentinelResourceAspect() {
        return new SentinelResourceAspect();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        SentinelWebMvcConfig config = new SentinelWebMvcConfig();
        config.setHttpMethodSpecify(true);
        config.setBlockExceptionHandler(jsonBlockExceptionHandler());
        registry.addInterceptor(new SentinelWebInterceptor(config)).addPathPatterns("/api/**");
        loadRules();
        log.info("Sentinel rules loaded: flow={}, degrade={}, paramFlow={}",
                properties.getFlowRules().size(),
                properties.getDegradeRules().size(),
                properties.getParamFlowRules().size());
    }

    private BlockExceptionHandler jsonBlockExceptionHandler() {
        return (HttpServletRequest request, HttpServletResponse response,
                String resource, BlockException ex) -> {
            log.warn("Sentinel blocked resource={} reason={}", resource, ex.getRule() != null ? ex.getRule().getLimitApp() : ex.getClass().getSimpleName());
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            objectMapper.writeValue(response.getWriter(), Map.of(
                    "code", 429,
                    "message", "请求过于频繁，请稍后再试",
                    "resource", resource == null ? "" : resource));
        };
    }

    private void loadRules() {
        List<FlowRule> flowRules = properties.getFlowRules().stream().map(p -> {
            FlowRule r = new FlowRule();
            r.setResource(p.getResource());
            r.setLimitApp(p.getLimitApp());
            r.setGrade(p.getGrade());
            r.setCount(p.getCount());
            r.setStrategy(p.getStrategy());
            r.setControlBehavior(p.getControlBehavior());
            return r;
        }).toList();
        FlowRuleManager.loadRules(flowRules);

        List<DegradeRule> degradeRules = properties.getDegradeRules().stream().map(p -> {
            DegradeRule r = new DegradeRule();
            r.setResource(p.getResource());
            r.setGrade(p.getGrade());
            r.setCount(p.getCount());
            r.setTimeWindow(p.getTimeWindow());
            r.setSlowRatioThreshold(p.getSlowRatioThreshold());
            r.setMinRequestAmount(p.getMinRequestAmount());
            r.setStatIntervalMs(p.getStatIntervalMs());
            return r;
        }).toList();
        DegradeRuleManager.loadRules(degradeRules);

        List<ParamFlowRule> paramFlowRules = properties.getParamFlowRules().stream().map(p -> {
            ParamFlowRule r = new ParamFlowRule();
            r.setResource(p.getResource());
            r.setParamIdx(p.getParamIdx());
            r.setGrade(p.getGrade());
            r.setCount(p.getCount());
            r.setDurationInSec(p.getDurationInSec());
            return r;
        }).toList();
        ParamFlowRuleManager.loadRules(paramFlowRules);
    }
}
