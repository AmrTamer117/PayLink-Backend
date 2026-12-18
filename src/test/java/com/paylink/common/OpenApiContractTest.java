package com.paylink.common;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OpenApiContractTest {

    private static final int EXPECTED_OPERATION_COUNT = 30;
    private static final Set<String> EXPECTED_TAGS = Set.of(
            "Authentication",
            "Accounts",
            "Wallets",
            "Biller Catalog",
            "Promotions",
            "Payments",
            "Notifications",
            "Reconciliation",
            "Biller Callbacks"
    );

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void openApiJsonYamlAndSwaggerUiArePublicAndComplete() throws Exception {
        MvcResult jsonResult = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode root = objectMapper.readTree(jsonResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(root.path("openapi").asString()).startsWith("3.");
        assertThat(root.path("components").path("securitySchemes").path("bearerAuth").path("scheme").asString())
                .isEqualTo("bearer");
        assertThat(root.path("components").path("schemas").has("ApiError")).isTrue();
        assertThat(root.path("components").path("schemas").has("CatalogError")).isTrue();

        Set<String> actualTags = new HashSet<>();
        for (JsonNode tag : root.path("tags")) {
            actualTags.add(tag.path("name").asString());
        }
        assertThat(root.path("tags").size()).isEqualTo(EXPECTED_TAGS.size());
        assertThat(actualTags).containsExactlyInAnyOrderElementsOf(EXPECTED_TAGS);

        assertThat(root.path("paths").path("/api/v1/admin/billers/{id}").path("put")
                .path("responses").path("400").path("content").path("application/json")
                .path("schema").path("$ref").asString())
                .isEqualTo("#/components/schemas/CatalogError");
        assertThat(root.path("paths").path("/api/v1/payments").path("post")
                .path("responses").path("422").path("content").path("application/json")
                .path("schema").path("$ref").asString())
                .isEqualTo("#/components/schemas/ApiError");

        int operationCount = 0;
        JsonNode pathsNode = root.path("paths");
        Iterator<String> pathNames = pathsNode.propertyNames().iterator();
        while (pathNames.hasNext()) {
            JsonNode pathItem = pathsNode.path(pathNames.next());
            operationCount += pathItem.size();
        }
        assertThat(operationCount).isEqualTo(EXPECTED_OPERATION_COUNT);

        MvcResult yamlResult = mockMvc.perform(get("/v3/api-docs.yaml"))
                .andExpect(status().isOk())
                .andReturn();
        String yamlContent = yamlResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(yamlContent).contains("openapi:");
        assertThat(yamlContent).contains("bearerAuth:");
        assertThat(yamlContent).contains("ApiError:");
        assertThat(yamlContent).contains("CatalogError:");

        if (Boolean.parseBoolean(System.getProperty("paylink.export.openapi", "false"))) {
            Path target = Path.of("docs", "openapi.yaml");
            Files.createDirectories(target.getParent());
            Files.writeString(target, yamlContent, StandardCharsets.UTF_8);
        }

        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());
    }
}
