package com.procuremate.common.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.procuremate.common.api.Result;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T0.4 角色校验：{@code @RequireRole} 不足时返回 403 + 10003。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Tag("it")
class RoleCheckAspectTest {

    @Autowired
    private MockMvc mockMvc;

    @TestConfiguration
    static class TestEndpoint {
        @RestController
        static class AdminOnlyController {
            @RequireRole("ADMIN")
            @GetMapping("/api/v1/test/admin-only")
            Result<String> adminOnly() {
                return Result.ok("ok");
            }
        }
    }

    private String token(String username) throws Exception {
        var result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"Passw0rd!\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String body = result.getResponse().getContentAsString();
        int start = body.indexOf("\"token\":\"") + 9;
        int end = body.indexOf('"', start);
        return body.substring(start, end);
    }

    @Test
    void buyerIsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/test/admin-only")
                        .header("Authorization", "Bearer " + token("buyer01")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("10003"));
    }

    @Test
    void adminIsAllowed() throws Exception {
        mockMvc.perform(get("/api/v1/test/admin-only")
                        .header("Authorization", "Bearer " + token("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"));
    }
}
