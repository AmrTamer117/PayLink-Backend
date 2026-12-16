package com.paylink.integration.controller;

import com.paylink.integration.dto.CallbackAckResponse;
import com.paylink.integration.service.BillerGatewayService;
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
public class CallbackController {

    public static final String TOPUPNET_SIGNATURE_HEADER = "X-TopUpNet-Signature";

    private final BillerGatewayService billerGatewayService;

    @PostMapping("/topupnet")
    public ResponseEntity<CallbackAckResponse> handleTopUpNetCallback(
            @RequestBody byte[] rawBody,
            @RequestHeader(value = TOPUPNET_SIGNATURE_HEADER, required = false) String signature
    ) {
        CallbackAckResponse response = billerGatewayService.processTopUpNetCallback(rawBody, signature);
        return ResponseEntity.ok(response);
    }
}
