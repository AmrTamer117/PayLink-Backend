package com.paylink.common.service;

import com.paylink.common.exception.InvalidRequestException;
import com.paylink.common.exception.ResourceNotFoundException;
import com.paylink.common.model.Configuration;
import com.paylink.common.repository.ConfigurationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ConfigurationServiceTest {

    @Mock
    private ConfigurationRepository configurationRepository;

    @InjectMocks
    private ConfigurationService configurationService;

    @Test
    void getDecimal_ValidValue_ReturnsExactBigDecimal() {
        when(configurationRepository.findByConfigKey(ConfigurationService.DAILY_LIMIT_BASIC))
                .thenReturn(Optional.of(configOf(ConfigurationService.DAILY_LIMIT_BASIC, "5000.00", "DECIMAL")));

        BigDecimal result = configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_BASIC);

        assertThat(result).isEqualByComparingTo(new BigDecimal("5000.00"));
    }

    @Test
    void getDecimal_WithWhitespace_TrimsAndParses() {
        when(configurationRepository.findByConfigKey(ConfigurationService.SINGLE_PAYMENT_MIN))
                .thenReturn(Optional.of(configOf(ConfigurationService.SINGLE_PAYMENT_MIN, "  5.00 ", "DECIMAL")));

        BigDecimal result = configurationService.getDecimal(ConfigurationService.SINGLE_PAYMENT_MIN);

        assertThat(result).isEqualByComparingTo(new BigDecimal("5.00"));
    }

    @Test
    void getDecimal_InvalidNumber_ThrowsIllegalStateException() {
        when(configurationRepository.findByConfigKey(ConfigurationService.DAILY_LIMIT_BASIC))
                .thenReturn(Optional.of(configOf(ConfigurationService.DAILY_LIMIT_BASIC, "not-a-decimal", "DECIMAL")));

        assertThatThrownBy(() -> configurationService.getDecimal(ConfigurationService.DAILY_LIMIT_BASIC))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ConfigurationService.DAILY_LIMIT_BASIC);
    }

    @Test
    void getInt_ValidValue_ReturnsParsedInteger() {
        when(configurationRepository.findByConfigKey(ConfigurationService.BILLER_TIMEOUT_SECONDS))
                .thenReturn(Optional.of(configOf(ConfigurationService.BILLER_TIMEOUT_SECONDS, "10", "INTEGER")));

        int result = configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS);

        assertThat(result).isEqualTo(10);
    }

    @Test
    void getInt_InvalidValue_ThrowsIllegalStateException() {
        when(configurationRepository.findByConfigKey(ConfigurationService.BILLER_TIMEOUT_SECONDS))
                .thenReturn(Optional.of(configOf(ConfigurationService.BILLER_TIMEOUT_SECONDS, "ten", "INTEGER")));

        assertThatThrownBy(() -> configurationService.getInt(ConfigurationService.BILLER_TIMEOUT_SECONDS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ConfigurationService.BILLER_TIMEOUT_SECONDS);
    }

    @Test
    void getString_ValidValue_ReturnsTrimmedString() {
        when(configurationRepository.findByConfigKey(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(Optional.of(configOf(ConfigurationService.UNKNOWN_RETRY_MINUTES, " 1,5,15 ", "CSV")));

        String result = configurationService.getString(ConfigurationService.UNKNOWN_RETRY_MINUTES);

        assertThat(result).isEqualTo("1,5,15");
    }

    @Test
    void getString_MissingKey_ThrowsResourceNotFoundException() {
        when(configurationRepository.findByConfigKey("MISSING_KEY"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> configurationService.getString("MISSING_KEY"))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("MISSING_KEY");
    }

    @Test
    void getIntList_ValidCsv_ReturnsParsedIntegerList() {
        when(configurationRepository.findByConfigKey(ConfigurationService.NOTIFICATION_RETRY_SECONDS))
                .thenReturn(Optional.of(configOf(
                        ConfigurationService.NOTIFICATION_RETRY_SECONDS,
                        "30, 120, 600",
                        "INT_LIST"
                )));

        List<Integer> result = configurationService.getIntList(ConfigurationService.NOTIFICATION_RETRY_SECONDS);

        assertThat(result).containsExactly(30, 120, 600);
    }

    @Test
    void getIntList_RetryMinutes_ReturnsAbsoluteOffsets() {
        when(configurationRepository.findByConfigKey(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(Optional.of(configOf(ConfigurationService.UNKNOWN_RETRY_MINUTES, "1,5,15", "INT_LIST")));

        List<Integer> result = configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES);

        assertThat(result).containsExactly(1, 5, 15);
    }

    @Test
    void getIntList_BlankValue_ThrowsIllegalStateException() {
        when(configurationRepository.findByConfigKey(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(Optional.of(configOf(ConfigurationService.UNKNOWN_RETRY_MINUTES, "   ", "INT_LIST")));

        assertThatThrownBy(() -> configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ConfigurationService.UNKNOWN_RETRY_MINUTES);
    }

    @Test
    void getIntList_MalformedEntry_ThrowsIllegalStateException() {
        when(configurationRepository.findByConfigKey(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(Optional.of(configOf(ConfigurationService.UNKNOWN_RETRY_MINUTES, "1,abc,15", "INT_LIST")));

        assertThatThrownBy(() -> configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ConfigurationService.UNKNOWN_RETRY_MINUTES);
    }

    @Test
    void getDecimal_MissingKey_ThrowsResourceNotFoundException() {
        when(configurationRepository.findByConfigKey(ConfigurationService.TOPUP_MAX_AMOUNT))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> configurationService.getDecimal(ConfigurationService.TOPUP_MAX_AMOUNT))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(ConfigurationService.TOPUP_MAX_AMOUNT);
    }

    @Test
    void getString_BlankKey_ThrowsInvalidRequestException() {
        assertThatThrownBy(() -> configurationService.getString("   "))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("blank");
    }

    @Test
    void getIntList_TrailingComma_ThrowsIllegalStateException() {
        when(configurationRepository.findByConfigKey(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .thenReturn(Optional.of(configOf(ConfigurationService.UNKNOWN_RETRY_MINUTES, "1,5,", "INT_LIST")));

        assertThatThrownBy(() -> configurationService.getIntList(ConfigurationService.UNKNOWN_RETRY_MINUTES))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ConfigurationService.UNKNOWN_RETRY_MINUTES);
    }

    private Configuration configOf(String key, String value, String valueType) {
        return Configuration.builder()
                .configKey(key)
                .value(value)
                .valueType(valueType)
                .build();
    }
}
