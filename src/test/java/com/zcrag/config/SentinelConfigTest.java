package com.zcrag.config;

import com.alibaba.csp.sentinel.adapter.spring.webmvc_v6x.SentinelWebInterceptor;
import com.alibaba.csp.sentinel.adapter.spring.webmvc_v6x.config.SentinelWebMvcConfig;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.FlowRuleManager;
import com.alibaba.csp.sentinel.slots.block.flow.param.ParamFlowRuleManager;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SentinelConfigTest {

    @RestController
    static class DummyController {
        @PostMapping("/api/v1/chat")
        public String chat() {
            return "ok";
        }
    }

    private SentinelProperties sampleProperties() {
        SentinelProperties props = new SentinelProperties();
        SentinelProperties.FlowRuleProps flow = new SentinelProperties.FlowRuleProps();
        flow.setResource("POST:/api/v1/chat");
        flow.setGrade(1);
        flow.setCount(1);
        props.setFlowRules(List.of(flow));

        SentinelProperties.DegradeRuleProps degrade = new SentinelProperties.DegradeRuleProps();
        degrade.setResource("llmCall");
        degrade.setGrade(0);
        degrade.setCount(30000);
        props.setDegradeRules(List.of(degrade));

        SentinelProperties.ParamFlowRuleProps param = new SentinelProperties.ParamFlowRuleProps();
        param.setResource("chatByUser");
        param.setParamIdx(0);
        param.setCount(15);
        props.setParamFlowRules(List.of(param));
        return props;
    }

    @Test
    void rulesLoadedFromProperties() {
        SentinelConfig config = new SentinelConfig(sampleProperties(), new ObjectMapper());
        config.addInterceptors(new InterceptorRegistry());

        assertThat(FlowRuleManager.getRules()).hasSize(1);
        assertThat(DegradeRuleManager.getRules()).hasSize(1);
        assertThat(ParamFlowRuleManager.getRules()).hasSize(1);
    }

    @Test
    void webInterceptorThrottlesWith429() throws Exception {
        SentinelWebMvcConfig mvcConfig = new SentinelWebMvcConfig();
        mvcConfig.setHttpMethodSpecify(true);
        mvcConfig.setBlockExceptionHandler((request, response, resource, ex) -> {
            response.setStatus(429);
            response.setContentType("application/json;charset=UTF-8");
            new ObjectMapper().writeValue(response.getWriter(),
                    java.util.Map.of("code", 429, "message", "请求过于频繁", "resource", resource));
        });

        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new DummyController())
                .addInterceptors(new SentinelWebInterceptor(mvcConfig))
                .build();

        mockMvc.perform(post("/api/v1/chat")).andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/chat"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(429));
    }
}
