package com.lin.aiagent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * 纯 WebFlux 栈下不会自动注册 {@link RestClient.Builder}，
 * Spring AI Alibaba DashScope 嵌入等组件仍依赖该 Bean。
 */
@Configuration
public class RestClientSupportConfig {

    @Bean
    public RestClient.Builder restClientBuilder() {
        return RestClient.builder();
    }
}
