package com.paylink.reconciliation.controller;

import com.paylink.authentication.security.CustomUserDetails;
import com.paylink.reconciliation.dto.ReconciliationViews;
import com.paylink.reconciliation.service.ReconciliationService;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/reconciliation")
@RequiredArgsConstructor
public class ReconciliationController {

    private static final long MAX_FILE_SIZE_BYTES = 1024 * 1024;
    private static final int MAX_FILE_NAME_LENGTH = 255;

    private final ReconciliationService reconciliationService;

    @PostMapping("/billers/{billerId}/settlement-files")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPPORT')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReconciliationViews.QueuedFileView submitSettlementFile(
            @AuthenticationPrincipal CustomUserDetails user,
            @PathVariable Long billerId,
            @RequestParam LocalDate businessDate,
            @RequestParam MultipartFile file) {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Settlement file is empty");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                    "Settlement file exceeds the 1 MB limit");
        }

        String content = decodeUtf8(file);
        String fileName = safeFileName(file.getOriginalFilename());
        return reconciliationService.enqueueSettlementFile(
                user.getUserId(), billerId, businessDate, fileName, content);
    }

    @GetMapping("/settlement-files/{fileId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPPORT')")
    public ReconciliationViews.SettlementFileView getSettlementFile(@PathVariable Long fileId) {
        return reconciliationService.getSettlementFile(fileId);
    }

    @GetMapping("/reports/{reportId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPPORT')")
    public ReconciliationViews.ReportView getReport(@PathVariable Long reportId) {
        return reconciliationService.getReport(reportId);
    }

    @PatchMapping("/items/{itemId}/review")
    @PreAuthorize("hasRole('SUPPORT')")
    public ReconciliationViews.ItemView reviewItem(
            @AuthenticationPrincipal CustomUserDetails user,
            @PathVariable Long itemId,
            @RequestParam @Size(max = 500) String note) {
        return reconciliationService.reviewItem(itemId, user.getUserId(), note);
    }

    private String decodeUtf8(MultipartFile file) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(file.getBytes()))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Settlement file must be UTF-8 encoded", exception);
        } catch (IOException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Unable to read settlement file", exception);
        }
    }

    private String safeFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return "settlement.csv";
        }
        String normalized = fileName.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (name.length() > MAX_FILE_NAME_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Settlement file name must not exceed 255 characters");
        }
        return name;
    }
}
