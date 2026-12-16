package com.paylink.integration.controller;

import com.paylink.common.exception.GlobalExceptionHandler;
import com.paylink.integration.dto.CallbackAckResponse;
import com.paylink.integration.exception.InvalidCallbackSignatureException;
import com.paylink.integration.service.BillerGatewayService;
import io.swagger.v3.oas.annotations.Operation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class CallbackControllerTest {

    @Mock
    private BillerGatewayService billerGatewayService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        CallbackController controller = new CallbackController(billerGatewayService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void handleTopUpNetCallback_ValidSignature_Returns200Processed() throws Exception {
        when(billerGatewayService.processTopUpNetCallback(any(byte[].class), eq("valid-sig")))
                .thenReturn(new CallbackAckResponse("PROCESSED", "TUN-EVT-1", "PAY-1", "Callback processed"));

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", "valid-sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"TUN-EVT-1\",\"reference\":\"PAY-1\",\"status\":\"success\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.eventId").value("TUN-EVT-1"))
                .andExpect(jsonPath("$.reference").value("PAY-1"));
    }

    @Test
    void handleTopUpNetCallback_DuplicateDelivery_Returns200DuplicateIgnored() throws Exception {
        when(billerGatewayService.processTopUpNetCallback(any(byte[].class), eq("valid-sig")))
                .thenReturn(new CallbackAckResponse(
                        "DUPLICATE_IGNORED", "TUN-EVT-1", "PAY-1", "Duplicate callback ignored"
                ));

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", "valid-sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"TUN-EVT-1\",\"reference\":\"PAY-1\",\"status\":\"success\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DUPLICATE_IGNORED"));
    }

    @Test
    void handleTopUpNetCallback_InvalidSignature_Returns401InvalidSignature() throws Exception {
        when(billerGatewayService.processTopUpNetCallback(any(byte[].class), eq("bad-sig")))
                .thenThrow(new InvalidCallbackSignatureException("Invalid TopUpNet callback signature"));

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .header("X-TopUpNet-Signature", "bad-sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"TUN-EVT-1\",\"reference\":\"PAY-1\",\"status\":\"success\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));
    }

    @Test
    void handleTopUpNetCallback_MissingSignatureHeader_Returns401InvalidSignature() throws Exception {
        when(billerGatewayService.processTopUpNetCallback(any(byte[].class), isNull()))
                .thenThrow(new InvalidCallbackSignatureException("Missing TopUpNet callback signature"));

        mockMvc.perform(post("/api/v1/callbacks/topupnet")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"eventId\":\"TUN-EVT-1\",\"reference\":\"PAY-1\",\"status\":\"success\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_SIGNATURE"));
    }

    @Test
    void callbackEndpoint_IsDocumentedWithOpenApiOperation() throws NoSuchMethodException {
        Method method = CallbackController.class.getMethod("handleTopUpNetCallback", byte[].class, String.class);
        Operation op = method.getAnnotation(Operation.class);
        assertThat(op).isNotNull();
        assertThat(op.summary()).isNotBlank();
    }
}
