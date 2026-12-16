package com.paylink.integration.adapter;

import com.paylink.integration.config.BillerIntegrationSettings;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Component
public class BillerHttpClient {

    private static final int MAX_RESPONSE_CHARACTERS = 65_536;

    private final HttpClient httpClient;

    public BillerHttpClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public HttpExchange post(
            BillerIntegrationSettings.AdapterSettings settings,
            String contentType,
            String body) {
        HttpRequest request = HttpRequest.newBuilder(settings.endpoint())
                .timeout(settings.timeout())
                .header("Content-Type", contentType)
                .header("Accept", "application/json, application/soap+xml, text/xml")
                .header("Authorization", "Bearer " + settings.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String responseBody = response.body();
            if (responseBody.length() > MAX_RESPONSE_CHARACTERS) {
                return new HttpExchange(response.statusCode(), null, false);
            }
            return new HttpExchange(response.statusCode(),
                    responseBody.replace(settings.apiKey(), "[REDACTED]"), false);
        } catch (java.net.http.HttpTimeoutException exception) {
            return HttpExchange.timeout();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return HttpExchange.timeout();
        } catch (IOException exception) {
            return HttpExchange.timeout();
        }
    }

    public record HttpExchange(int statusCode, String body, boolean timedOut) {
        public static HttpExchange timeout() {
            return new HttpExchange(0, null, true);
        }
    }
}
