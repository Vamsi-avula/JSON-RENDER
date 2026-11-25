package com.wms.platform.config;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.HEAD;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
    private static final String[] HEALTH_PATHS = {
        "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"
    };

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, Environment environment) throws Exception {
        boolean production = environment.acceptsProfiles(Profiles.of("prod"));
        http.authorizeHttpRequests(authorize -> {
            authorize.requestMatchers(GET, HEALTH_PATHS).permitAll()
                .requestMatchers(HEAD, HEALTH_PATHS).permitAll();
            if (production) {
                authorize.anyRequest().denyAll();
            } else {
                authorize.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                    .anyRequest().authenticated();
            }
        });
        if (!production) {
            http.httpBasic(Customizer.withDefaults());
        }
        return http.build();
    }
}
