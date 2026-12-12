package com.example.hardening;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ConsumerApp.class, properties = {
        "spring.datasource.url=jdbc:h2:mem:hardeningaudit;DB_CLOSE_DELAY=-1",
        "flashapi.audit.enabled=false"
})
@AutoConfigureMockMvc
class AuditDisabledTest {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @Test
    void nothingIsAuditedWhenAuditIsDisabled() throws Exception {
        mvc.perform(post("/api/documents").header("X-Tenant-Id", "a")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"quiet\"}"))
                .andExpect(status().isCreated());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flash_audit_log", Integer.class)).isZero();
    }
}
