package com.example.hardening;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.hackermanme.flashapi.annotation.FlashAudit;
import io.github.hackermanme.flashapi.annotation.FlashEntity;
import io.github.hackermanme.flashapi.audit.AuditRelay;
import io.github.hackermanme.flashapi.audit.AuditSink;
import io.github.hackermanme.flashapi.audit.HttpAuditSink;
import jakarta.persistence.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import support.WithMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = {ConsumerApp.class, AuditRelayTest.Central.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:auditrelay;DB_CLOSE_DELAY=-1",
        "flashapi.audit.chain-secret=only-the-auditors-know"
})
@WithMockMvc
class AuditRelayTest {

    @Entity(name = "Payslip")
    @FlashEntity(tenantField = "tenantId")
    @FlashAudit(trackFields = true)
    public static class Payslip {
        @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
        @Column(nullable = false)
        String label;
        Integer amount;
        String tenantId;
    }

    private static final List<Long> DELIVERED = new CopyOnWriteArrayList<>();
    private static volatile boolean down;

    @TestConfiguration
    static class Central {
        @Bean
        AuditSink central() {
            return entries -> {
                if (down) throw new IOException("central audit is down");
                entries.forEach(entry -> DELIVERED.add(entry.getId()));
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuditRelay relay;

    @BeforeEach
    void restore() {
        down = false;
        relay.relay();
        DELIVERED.clear();
    }

    private void create(String label) throws Exception {
        mvc.perform(post("/api/payslips").header("X-Tenant-Id", "acme").header("X-Correlation-Id", "run-7")
                .header("User-Agent", "Payroll/" + "x".repeat(400)).with(user("alice"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"label\":" + label + ",\"amount\":1}"));
    }

    private List<Long> allIds() {
        return jdbc.queryForList("SELECT id FROM flash_audit_log ORDER BY id", Long.class);
    }

    private JsonNode verify() throws Exception {
        return new ObjectMapper().readTree(mvc.perform(get("/api/audit/verify").with(user("boss").roles("ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void theVerificationIsDocumented() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/docs/openapi.json"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.paths['/api/audit/verify'].get").exists());
    }

    @Test
    void entriesTellWhereTheChangeCameFrom() throws Exception {
        create("\"context\"");
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM flash_audit_log ORDER BY id DESC LIMIT 1");
        assertThat(row).containsEntry("PERFORMED_BY", "alice").containsEntry("TENANT_ID", "acme")
                .containsEntry("CORRELATION_ID", "run-7").containsEntry("IP", "127.0.0.1");
        assertThat((String) row.get("USER_AGENT")).startsWith("Payroll/xxx").hasSize(255);
    }

    /** As applications write their own: nothing asks for a public class. */
    private static final class ApiKey extends org.springframework.security.authentication.AbstractAuthenticationToken {
        ApiKey() {
            super(List.of());
            setAuthenticated(true);
        }

        @Override public Object getCredentials() { return ""; }
        @Override public Object getPrincipal() { return "robot"; }
    }

    @Test
    void aPrivateAuthenticationClassStillHasAName() throws Exception {
        mvc.perform(post("/api/payslips").header("X-Tenant-Id", "acme")
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                        .authentication(new ApiKey()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"key\",\"amount\":1}"))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT performed_by FROM flash_audit_log ORDER BY id DESC LIMIT 1", String.class))
                .isEqualTo("robot");
    }

    @Test
    void nothingIsLostWhileTheSinkIsDown() throws Exception {
        List<Long> before = allIds();
        down = true;
        create("\"one\"");
        create("\"two\"");
        create("null");
        assertThatThrownBy(() -> relay.relay()).hasRootCauseMessage("central audit is down");
        assertThat(DELIVERED).isEmpty();

        down = false;
        relay.relay();
        relay.relay();
        List<Long> created = new ArrayList<>(allIds());
        created.removeAll(before);
        assertThat(created).hasSize(2);
        assertThat(DELIVERED).containsExactlyElementsOf(created);
    }

    @Test
    void instancesShareTheWork() throws Exception {
        List<Long> before = allIds();
        for (int i = 0; i < 30; i++) create("\"n" + i + "\"");
        try (var instances = Executors.newFixedThreadPool(4)) {
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) runs.add(instances.submit(() -> relay.relay()));
            for (Future<?> run : runs) run.get();
        }
        List<Long> created = new ArrayList<>(allIds());
        created.removeAll(before);
        assertThat(DELIVERED).containsExactlyInAnyOrderElementsOf(created);
        assertThat(verify().get("valid").asBoolean()).isTrue();
    }

    @Test
    void anyChangeToThePastBreaksTheChain() throws Exception {
        create("\"a\"");
        create("\"b\"");
        create("\"c\"");
        relay.relay();
        JsonNode sound = verify();
        assertThat(sound.get("valid").asBoolean()).isTrue();
        assertThat(sound.get("first").asLong()).isEqualTo(1);
        assertThat(sound.get("checked").asInt()).isEqualTo(allIds().size());
        assertThat(sound.get("unsealed").asInt()).isZero();
        assertThat(sound.get("head").get("number").asLong()).isEqualTo(allIds().size());
        assertThat(sound.get("head").get("hash").asText()).matches("[0-9a-f]{64}");

        long target = sound.get("head").get("number").asLong() - 1;
        for (String column : List.of("performed_by", "entity_id", "tenant_id", "ip")) {
            String original = jdbc.queryForObject("SELECT " + column + " FROM flash_audit_log WHERE seal_number=?",
                    String.class, target);
            jdbc.update("UPDATE flash_audit_log SET " + column + "='forged' WHERE seal_number=?", target);
            JsonNode forged = verify();
            assertThat(forged.get("valid").asBoolean()).as(column).isFalse();
            assertThat(forged.get("brokenAt").asLong()).isEqualTo(target);
            jdbc.update("UPDATE flash_audit_log SET " + column + "=? WHERE seal_number=?", original, target);
        }
        assertThat(verify().get("valid").asBoolean()).isTrue();

        // a hole in the middle
        jdbc.update("UPDATE flash_audit_log SET seal_number=-1 WHERE seal_number=?", target);
        assertThat(verify().get("valid").asBoolean()).isFalse();
        jdbc.update("UPDATE flash_audit_log SET seal_number=? WHERE seal_number=-1", target);

        // archiving the oldest entries is legitimate, and visible
        jdbc.update("UPDATE flash_audit_log SET seal_number=NULL WHERE seal_number=1");
        JsonNode archived = verify();
        assertThat(archived.get("valid").asBoolean()).isTrue();
        assertThat(archived.get("first").asLong()).isEqualTo(2);
        jdbc.update("UPDATE flash_audit_log SET seal_number=1 WHERE seal_number IS NULL");
    }

    @Test
    void onlyAdministratorsMayVerify() throws Exception {
        mvc.perform(get("/api/audit/verify")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/audit/verify").with(user("alice"))).andExpect(status().isForbidden());
    }

    @Test
    void entriesWrittenBeforeTheUpgradeAreSealedButNotSent() throws Exception {
        jdbc.update("INSERT INTO flash_audit_log (entity_type, entity_id, action, performed_by, timestamp) "
                + "VALUES ('Payslip', '1', 'CREATE', 'old', CURRENT_TIMESTAMP)");
        relay.relay();
        assertThat(DELIVERED).isEmpty();
        assertThat(verify().get("unsealed").asInt()).isZero();
    }

    @Test
    void theHttpSinkSendsBatchesAndReportsRefusals() throws Exception {
        create("\"http\"");
        var entry = new AuditEntryReader(jdbc).last();
        var received = new LinkedBlockingQueue<JsonNode>();
        var status = new int[]{204};
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", exchange -> {
            if ("Bearer t0ken".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                received.add(new ObjectMapper().readTree(exchange.getRequestBody()));
            }
            exchange.sendResponseHeaders(status[0], -1);
            exchange.close();
        });
        server.start();
        try {
            var sink = new HttpAuditSink("http://localhost:" + server.getAddress().getPort() + "/", "Bearer t0ken",
                    "payroll", Duration.ofSeconds(5));
            sink.send(List.of(entry));
            JsonNode body = received.poll();
            assertThat(body.get("source").asText()).isEqualTo("payroll");
            assertThat(body.get("entries").get(0).get("performedBy").asText()).isEqualTo("alice");
            assertThat(body.get("entries").get(0).get("timestamp").isTextual()).isTrue();

            status[0] = 503;
            assertThatThrownBy(() -> sink.send(List.of(entry))).hasMessageContaining("503");
        } finally {
            server.stop(0);
        }
    }

    private record AuditEntryReader(JdbcTemplate jdbc) {
        io.github.hackermanme.flashapi.audit.AuditEntry last() {
            return io.github.hackermanme.flashapi.audit.AuditEntry.builder().entityType("Payslip").entityId("1")
                    .action(io.github.hackermanme.flashapi.audit.AuditAction.CREATE)
                    .performedBy(jdbc.queryForObject(
                            "SELECT performed_by FROM flash_audit_log ORDER BY id DESC LIMIT 1", String.class)).build();
        }
    }
}
