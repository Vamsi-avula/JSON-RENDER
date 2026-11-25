package com.wms.platform.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {
    @Bean
    OpenAPI wmsPlatformOpenApi() {
        return new OpenAPI().info(new Info()
            .title("WMS Platform API")
            .version("v1")
            .description("Application-owned APIs for configuration-driven Oracle WMS RF screens"));
    }
}
