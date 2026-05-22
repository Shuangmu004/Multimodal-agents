package com.lin.aiagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableAsync
public class LinAiAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(LinAiAgentApplication.class, args);
    }
}
