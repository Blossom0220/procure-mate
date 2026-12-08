package com.procuremate.common.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.procuremate.common.api.Result;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T0.5 幂等拦截器验收：
 * 1) 同 key 同 body 重复提交只执行一次，第二次回放首次响应；
 * 2) 同 key 不同 body 返回 10007；
 * 3) 不带 key 时每次都会执行。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Tag("it")
class IdempotencyFilterTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private String token;

    private static final AtomicInteger CALLS = new AtomicInteger();

    @TestConfiguration
    static class TestEndpoints {
        @RestController
        static class EchoController {
            @PostMapping("/api/v1/test/echo")
            Result<Map<String, Object>> echo(@RequestBody Map<String, Object> body) {
                return Result.ok(Map.of("call", CALLS.incrementAndGet(), "body", body));
            }
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        CALLS.set(0);
        jdbcTemplate.update("delete from pf_idempotency where request_path = '/api/v1/test/echo'");
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"buyer01\",\"password\":\"Passw0rd!\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(login.getResponse().getContentAsString());
        token = json.path("data").path("token").asText();
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("delete from pf_idempotency where request_path = '/api/v1/test/echo'");
    }

    @Test
    void replaySameKeyAndBody() throws Exception {
        String body = "{\"itemCode\":\"CAP-0402-10UF-25V\",\"qty\":\"200\"}";

        MvcResult first = mockMvc.perform(post("/api/v1/test/echo")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "replay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();

        MvcResult second = mockMvc.perform(post("/api/v1/test/echo")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "replay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();

        assertEquals(first.getResponse().getContentAsString(), second.getResponse().getContentAsString());
        assertEquals(1, CALLS.get(), "重复请求不应再次执行业务");
    }

    @Test
    void sameKeyDifferentBodyIsRejected() throws Exception {
        mockMvc.perform(post("/api/v1/test/echo")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "conflict-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qty\":\"200\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/test/echo")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "conflict-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qty\":\"201\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("10007"));

        assertEquals(1, CALLS.get());
    }

    @Test
    void missingKeyExecutesEveryTime() throws Exception {
        String body = "{\"x\":1}";
        MvcResult first = mockMvc.perform(post("/api/v1/test/echo")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        MvcResult second = mockMvc.perform(post("/api/v1/test/echo")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();

        assertNotEquals(first.getResponse().getContentAsString(), second.getResponse().getContentAsString());
        assertEquals(2, CALLS.get());
    }
}
