package com.example.geminitracker;

import com.example.geminitracker.observability.PiiRedactor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        properties = {
                "server.port=18088",
                "llm.mode=mock",
                "management.tracing.enabled=false"
        }
)
class Track4ObservabilityTests {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void piiRedactorMasksEmailPhonePanAndKeys() {
        String raw = "Email test.user@example.com phone +919876543210 PAN ABCDE1234F key=AIzaSyFakeKeyValue1234567890";
        String redacted = PiiRedactor.redact(raw);

        assertFalse(redacted.contains("test.user@example.com"));
        assertFalse(redacted.contains("9876543210"));
        assertFalse(redacted.contains("ABCDE1234F"));
        assertFalse(redacted.contains("AIzaSyFakeKeyValue1234567890"));
        assertTrue(redacted.contains("[REDACTED_EMAIL]"));
        assertTrue(redacted.contains("[REDACTED_PHONE]"));
        assertTrue(redacted.contains("[REDACTED_PAN]"));
        assertTrue(redacted.contains("[REDACTED_KEY]"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void ragEndpointRedactsPiiAndDetectsPoorRetrieval() {
        ResponseEntity<Map> response = restTemplate.postForEntity(
                "/rag",
                Map.of(
                        "query", "Help rahul@example.com PAN ABCDE1234F",
                        "prompt_version", "v2",
                        "simulate", "poor_retrieval"
                ),
                Map.class
        );
        assertEquals(HttpStatus.OK, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals("v2", body.get("promptVersion"));
        assertEquals(true, body.get("piiDetectedAndRedacted"));
        assertEquals(true, body.get("poorRetrieval"));
        assertFalse(String.valueOf(body.get("queryRedacted")).contains("rahul@example.com"));
        assertTrue(Double.parseDouble(String.valueOf(body.get("costInr"))) >= 0.0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void agentEndpointInvokesMcpToolAndHandlesRetryLoop() {
        ResponseEntity<Map> response = restTemplate.postForEntity(
                "/agent",
                Map.of(
                        "query", "Check my refund status",
                        "prompt_version", "v1",
                        "simulate", "retry_loop"
                ),
                Map.class
        );
        assertEquals(HttpStatus.OK, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(2, Integer.parseInt(String.valueOf(body.get("mcpRetries"))));
        assertNotNull(body.get("toolResults"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void askEndpointFlagsSilentHttp200Failure() {
        ResponseEntity<Map> response = restTemplate.postForEntity(
                "/ask",
                Map.of(
                        "query", "Hello support",
                        "prompt_version", "v1",
                        "simulate", "silent_failure"
                ),
                Map.class
        );
        assertEquals(HttpStatus.OK, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);
        assertEquals(true, body.get("silentFailure"));
        assertEquals("empty_http_200_response", body.get("failureReason"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void mcpToolsListAndOpenApiDocsAreAvailable() {
        ResponseEntity<Map> toolsResp = restTemplate.getForEntity("/mcp/tools", Map.class);
        assertEquals(HttpStatus.OK, toolsResp.getStatusCode());
        assertNotNull(toolsResp.getBody());
        assertTrue(String.valueOf(toolsResp.getBody().get("tools")).contains("order_lookup"));

        ResponseEntity<String> docsResp = restTemplate.getForEntity("/v3/api-docs", String.class);
        assertEquals(HttpStatus.OK, docsResp.getStatusCode());
        assertNotNull(docsResp.getBody());
        assertTrue(docsResp.getBody().contains("/ask"));
        assertTrue(docsResp.getBody().contains("/rag"));
        assertTrue(docsResp.getBody().contains("/agent"));
    }

    @Test
    void prometheusMetricsAreBoundedAndExposeTrack4Series() {
        restTemplate.postForEntity(
                "/agent",
                Map.of(
                        "query", "Refund status for order #123",
                        "model", "unbounded-user-model-xyz",
                        "prompt_version", "v2"
                ),
                Map.class
        );

        ResponseEntity<String> promResp = restTemplate.getForEntity("/actuator/prometheus", String.class);
        assertEquals(HttpStatus.OK, promResp.getStatusCode());
        String metrics = promResp.getBody();
        assertNotNull(metrics);
        assertTrue(metrics.contains("llm_requests_total"));
        assertTrue(metrics.contains("llm_cost_inr_total"));
        assertTrue(metrics.contains("mcp_tool_calls_total"));
        assertTrue(metrics.contains("model=\"other\""));
        assertFalse(metrics.contains("unbounded-user-model-xyz"));
    }
}
