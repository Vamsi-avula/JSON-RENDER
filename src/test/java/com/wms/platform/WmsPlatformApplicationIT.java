package com.wms.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"wms.rf.mock.enabled=true", "wms.rf.oracle-test.enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles({"test", "dev", "prod"})
class WmsPlatformApplicationIT {
    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6-alpine")
        .withDatabaseName("wms_platform")
        .withUsername("wms_platform")
        .withPassword("integration_test_password");

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void connectsToPostgres() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.isValid(2)).isTrue();
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("PostgreSQL");
        }
    }

    @Test
    void productionHealthEndpointsArePublicAndHideComponentDetails() throws Exception {
        for (String path : new String[] {
            "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"
        }) {
            mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
        }
    }

    @Test
    void productionDeniesOtherRoutesAndHasNoGeneratedUser() throws Exception {
        mvc.perform(get("/actuator/info")).andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/rf/csrf")).andExpect(status().isForbidden());
        assertThat(context.containsBean("rfSessionController")).isFalse();
        assertThat(context.getBeansOfType(UserDetailsService.class)).isEmpty();
    }

    @Test
    void configuredMapperOmitsNullProperties() throws Exception {
        assertThat(mapper.writeValueAsString(new ExampleResponse("sample", null)))
            .isEqualTo("{\"name\":\"sample\"}");
    }

    private record ExampleResponse(String name, String optional) {}
}
