package com.smartretail.pricemonitor.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "gemini")
@Getter
@Setter
public class GeminiProperties {
    @Value("${gemini.api-key:${gemini.api.key:${gemini.apiKey:${GEMINI_API_KEY:}}}}")
    private String apiKey;

    @Value("${gemini.model:${GEMINI_MODEL:gemini-3.5-flash}}")
    private String model = "gemini-3.5-flash";
}
