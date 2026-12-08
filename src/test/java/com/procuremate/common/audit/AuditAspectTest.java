package com.procuremate.common.audit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T0.5 审计切面验收：登录成功后应写一条 {@code AUTH_LOGIN} 审计记录，且带 traceId。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Tag("it")
class AuditAspectTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("delete from pf_audit_log where action = 'AUTH_LOGIN'");
    }

    @Test
    void loginWritesAuditLog() throws Exception {
        int before = count();
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"admin\",\"password\":\"Passw0rd!\"}"))
                .andExpect(status().isOk());

        assertEquals(before + 1, count(), "登录成功应新增一条审计");

        String traceId = jdbcTemplate.queryForObject(
                "select trace_id from pf_audit_log where action = 'AUTH_LOGIN' order by id desc limit 1",
                String.class);
        assertEquals(12, traceId.length(), "traceId 应为 12 位");
    }

    private int count() {
        Integer value = jdbcTemplate.queryForObject(
                "select count(*) from pf_audit_log where action = 'AUTH_LOGIN' and entity_id = '1'",
                Integer.class);
        return value == null ? 0 : value;
    }
}
