package com.paylink;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AuthControllerIntegrationTest {

    private static final String REGISTER_URL = "/api/v1/auth/register";
    private static final String LOGIN_URL = "/api/v1/auth/login";
    private static final String PROTECTED_USER_URL = "/api/v1/wallets/me";
    private static final String ADMIN_ONLY_URL = "/api/v1/admin/users";
    private static final String DEFAULT_PASSWORD = "StrongP@ss123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void register_ValidEgyptianPhoneAndStrongPassword_Returns201() throws Exception {
        Map<String, String> payload = Map.of(
                "fullName", "Amr Tamer",
                "email", "amr.tamer@example.com",
                "phoneNumber", "01012345678",
                "password", DEFAULT_PASSWORD
        );

        mockMvc.perform(post(REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"));
    }

    @Test
    void register_DuplicateEmail_Returns409() throws Exception {
        registerUser("First User", "duplicate@example.com", "01011111111");

        Map<String, String> duplicateEmailPayload = Map.of(
                "fullName", "Second User",
                "email", "duplicate@example.com",
                "phoneNumber", "01122222222",
                "password", DEFAULT_PASSWORD
        );

        mockMvc.perform(post(REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(duplicateEmailPayload)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_ACCOUNT"));
    }

    @Test
    void register_DuplicatePhone_Returns409() throws Exception {
        registerUser("First User", "first@example.com", "01233333333");

        Map<String, String> duplicatePhonePayload = Map.of(
                "fullName", "Second User",
                "email", "second@example.com",
                "phoneNumber", "01233333333",
                "password", DEFAULT_PASSWORD
        );

        mockMvc.perform(post(REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(duplicatePhonePayload)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_ACCOUNT"));
    }

    @Test
    void register_InvalidEgyptianPhone_Returns400() throws Exception {
        Map<String, String> invalidPhonePayload = Map.of(
                "fullName", "Invalid Phone User",
                "email", "valid.email@example.com",
                "phoneNumber", "01912345678",
                "password", DEFAULT_PASSWORD
        );

        mockMvc.perform(post(REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidPhonePayload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.phoneNumber").isNotEmpty());
    }

    @Test
    void register_WeakPassword_Returns400() throws Exception {
        Map<String, String> weakPasswordPayload = Map.of(
                "fullName", "Weak Password User",
                "email", "weak.pass@example.com",
                "phoneNumber", "01544444444",
                "password", "123"
        );

        mockMvc.perform(post(REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(weakPasswordPayload)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details.password").isNotEmpty());
    }

    @Test
    void login_ValidCredentials_Returns200AndJwt() throws Exception {
        registerUser("Login User", "login@example.com", "01055555555");

        String token = loginAndExtractToken("01055555555");

        assertThat(token).isNotBlank();
    }

    @Test
    void login_BadCredentials_Returns401() throws Exception {
        registerUser("Login User", "badcred@example.com", "01066666666");

        Map<String, String> wrongPasswordPayload = Map.of(
                "phoneNumber", "01066666666",
                "password", "WrongP@ssword!"
        );

        mockMvc.perform(post(LOGIN_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(wrongPasswordPayload)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_FAILED"));
    }

    @Test
    void protectedEndpoint_MissingJwt_Returns401() throws Exception {
        mockMvc.perform(get(PROTECTED_USER_URL))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    @Test
    void protectedEndpoint_InvalidJwt_Returns401() throws Exception {
        mockMvc.perform(get(PROTECTED_USER_URL)
                        .header("Authorization", "Bearer invalid.malformed.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));
    }

    @Test
    void adminEndpoint_UserRoleJwt_Returns403() throws Exception {
        registerUser("Regular User", "user@example.com", "01077777777");
        String userJwt = loginAndExtractToken("01077777777");

        mockMvc.perform(get(ADMIN_ONLY_URL)
                        .header("Authorization", "Bearer " + userJwt))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
    }

    private void registerUser(String fullName, String email, String phoneNumber) throws Exception {
        Map<String, String> payload = Map.of(
                "fullName", fullName,
                "email", email,
                "phoneNumber", phoneNumber,
                "password", DEFAULT_PASSWORD
        );

        mockMvc.perform(post(REGISTER_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isCreated());
    }

    private String loginAndExtractToken(String phoneNumber) throws Exception {
        Map<String, String> loginPayload = Map.of(
                "phoneNumber", phoneNumber,
                "password", DEFAULT_PASSWORD
        );

        MvcResult result = mockMvc.perform(post(LOGIN_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginPayload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("accessToken").asString();
    }
}
