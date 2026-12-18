package com.paylink.integration.controller;

import com.paylink.integration.dto.CallbackAckResponse;
import com.paylink.integration.service.BillerGatewayService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/callbacks")
@RequiredArgsConstructor
@Tag(name = "Biller Callbacks", description = "HMAC-authenticated asynchronous biller webhook callbacks")
@SecurityRequirements
public class CallbackController {

    public static final String TOPUPNET_SIGNATURE_HEADER = "X-TopUpNet-Signature";

    private final BillerGatewayService billerGatewayService;

    @PostMapping("/topupnet")
    @Operation(
            summary = "Receive signed TopUpNet asynchronous payment callback",
            description = "Verifies X-TopUpNet-Signature (HMAC-SHA256), persists BillerCallback, ignores duplicates "
                    + "idempotently with HTTP 200, and emits BillerResultReceived to Payment Processing."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Callback processed or duplicate ignored idempotently"),
            @ApiResponse(responseCode = "400", description = "Malformed or unsupported callback payload"),
            @ApiResponse(responseCode = "401", description = "Missing or invalid HMAC signature (INVALID_SIGNATURE)")
    })
    public ResponseEntity<CallbackAckResponse> handleTopUpNetCallback(
            @RequestBody(required = false) byte[] rawBody,
            @Parameter(description = "Hex-encoded HMAC-SHA256 signature of the raw UTF-8 callback body", required = true)
            @RequestHeader(value = TOPUPNET_SIGNATURE_HEADER, required = false) String signature
    ) {
        CallbackAckResponse response = billerGatewayService.processTopUpNetCallback(rawBody, signature);
        return ResponseEntity.ok(response);
    }
}
