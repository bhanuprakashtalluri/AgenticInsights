package org.example.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AIConfig {
    private static final Logger log = LoggerFactory.getLogger(AIConfig.class);

    @Value("${spring.ai.openai.base-url:}")
    private String baseUrl;

    @Value("${spring.ai.openai.chat.model:}")
    private String legacyModel;

    @Value("${spring.ai.openai.chat.options.model:}")
    private String optionsModel;

    @PostConstruct
    void logAiConfig() {
        log.info("Spring AI configured with base-url='{}', legacyModel='{}', optionsModel='{}'", baseUrl, legacyModel, optionsModel);
    }
}
