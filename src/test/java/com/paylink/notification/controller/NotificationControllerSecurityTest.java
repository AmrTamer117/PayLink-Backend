package com.paylink.notification.controller;

import com.paylink.authentication.config.SecurityConfig;
import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.authentication.security.CustomUserDetailsService;
import com.paylink.authentication.security.JwtAuthenticationFilter;
import com.paylink.authentication.security.JwtTokenProvider;
import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.common.model.PreferredLanguage;
import com.paylink.notification.model.Channel;
import com.paylink.notification.model.DeliveryStatus;
import com.paylink.notification.model.Notification;
import com.paylink.notification.service.NotificationService;
import com.paylink.wallet.model.AdminAccount;
import com.paylink.wallet.model.Agent;
import com.paylink.wallet.model.Customer;
import com.paylink.wallet.model.Role;
import com.paylink.wallet.model.SupportAccount;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = NotificationController.class)
@Import({
        SecurityConfig.class,
        JwtAuthenticationFilter.class,
        GlobalExceptionHandler.class,
        NotificationControllerSecurityTest.DisableDuplicateJwtFilterRegistration.class
})
class NotificationControllerSecurityTest {

    @TestConfiguration
    static class DisableDuplicateJwtFilterRegistration {
        @Bean
        FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterRegistration(JwtAuthenticationFilter filter) {
            FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setEnabled(false);
            return registration;
        }
    }

    private static final Instant CREATED_AT = Instant.parse("2026-12-16T12:00:00Z");
    private static final Instant DELIVERED_AT = Instant.parse("2026-12-16T12:00:01Z");
    private static final Instant NEXT_RETRY = Instant.parse("2026-12-16T12:00:30Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotificationService notificationService;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @Test
    void unauthenticatedRequest_Returns401Unauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/notifications/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHORIZED"));

        verifyNoInteractions(notificationService);
    }

    @Test
    void customerJwt_ReturnsOnlyAuthenticatedCustomersNotificationsWithMappedFields() throws Exception {
        Customer customer42 = Customer.builder()
                .id(42L)
                .role(Role.CUSTOMER)
                .fullName("Customer 42")
                .phoneNumber("01012345678")
                .email("c42@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt("cust-42-token", new CustomUserDetails(customer42));

        Notification deliveredPush = Notification.builder()
                .id(101L)
                .userId(42L)
                .channel(Channel.PUSH)
                .messageType("PAYMENT_COMPLETED")
                .message("PayLink - Payment Completed | Biller: ElectroCo | Ref: PAY-1")
                .language(PreferredLanguage.EN)
                .status(DeliveryStatus.DELIVERED)
                .retryCount(0)
                .nextRetryAt(null)
                .lastError(null)
                .deliveredAt(DELIVERED_AT)
                .createdAt(CREATED_AT)
                .build();

        Notification pendingSms = Notification.builder()
                .id(102L)
                .userId(42L)
                .channel(Channel.SMS)
                .messageType("PAYMENT_COMPLETED")
                .message("PayLink - تم الدفع بنجاح | الجهة: ElectroCo")
                .language(PreferredLanguage.AR)
                .status(DeliveryStatus.PENDING)
                .retryCount(1)
                .nextRetryAt(NEXT_RETRY)
                .lastError("SMS provider outage")
                .deliveredAt(null)
                .createdAt(CREATED_AT)
                .build();

        when(notificationService.getNotificationsForUser(42L))
                .thenReturn(List.of(deliveredPush, pendingSms));

        mockMvc.perform(get("/api/v1/notifications/me")
                        .header("Authorization", "Bearer cust-42-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(101))
                .andExpect(jsonPath("$[0].channel").value("PUSH"))
                .andExpect(jsonPath("$[0].messageType").value("PAYMENT_COMPLETED"))
                .andExpect(jsonPath("$[0].language").value("EN"))
                .andExpect(jsonPath("$[0].status").value("DELIVERED"))
                .andExpect(jsonPath("$[0].retryCount").value(0))
                .andExpect(jsonPath("$[0].deliveredAt").value(DELIVERED_AT.toString()))
                .andExpect(jsonPath("$[1].id").value(102))
                .andExpect(jsonPath("$[1].channel").value("SMS"))
                .andExpect(jsonPath("$[1].language").value("AR"))
                .andExpect(jsonPath("$[1].status").value("PENDING"))
                .andExpect(jsonPath("$[1].retryCount").value(1))
                .andExpect(jsonPath("$[1].nextRetryAt").value(NEXT_RETRY.toString()))
                .andExpect(jsonPath("$[1].lastError").value("SMS provider outage"));

        verify(notificationService).getNotificationsForUser(42L);
        verifyNoMoreInteractions(notificationService);
    }

    @Test
    void customerJwt_WhenNoNotifications_Returns200EmptyArray() throws Exception {
        Customer customer99 = Customer.builder()
                .id(99L)
                .role(Role.CUSTOMER)
                .fullName("Customer 99")
                .phoneNumber("01088888888")
                .email("c99@paylink.eg")
                .passwordHash("hash")
                .build();
        stubJwt("cust-99-token", new CustomUserDetails(customer99));
        when(notificationService.getNotificationsForUser(99L)).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/notifications/me")
                        .header("Authorization", "Bearer cust-99-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        verify(notificationService).getNotificationsForUser(99L);
    }

    @Test
    void nonCustomerRoles_AdminSupportAndAgentReceive403Forbidden() throws Exception {
        AdminAccount admin = AdminAccount.builder()
                .id(1L).role(Role.ADMIN).fullName("Admin")
                .phoneNumber("01212345678").email("admin@paylink.eg").passwordHash("hash").build();
        SupportAccount support = SupportAccount.builder()
                .id(2L).role(Role.SUPPORT).fullName("Support")
                .phoneNumber("01112345678").email("support@paylink.eg").passwordHash("hash").build();
        Agent agent = Agent.builder()
                .id(3L).role(Role.AGENT).fullName("Agent")
                .phoneNumber("01512345678").email("agent@paylink.eg").passwordHash("hash").build();

        stubJwt("admin-token", new CustomUserDetails(admin));
        stubJwt("support-token", new CustomUserDetails(support));
        stubJwt("agent-token", new CustomUserDetails(agent));

        for (String token : List.of("admin-token", "support-token", "agent-token")) {
            mockMvc.perform(get("/api/v1/notifications/me")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.errorCode").value("ACCESS_DENIED"));
        }

        verifyNoInteractions(notificationService);
    }

    private void stubJwt(String token, CustomUserDetails userDetails) {
        when(jwtTokenProvider.validateAccessToken(token)).thenReturn(true);
        when(jwtTokenProvider.extractPhoneNumber(token)).thenReturn(userDetails.getUsername());
        when(customUserDetailsService.loadUserByUsername(userDetails.getUsername())).thenReturn(userDetails);
    }
}
