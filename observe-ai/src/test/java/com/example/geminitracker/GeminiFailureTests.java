package com.example.geminitracker;

import com.example.geminitracker.service.GeminniCostService;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GeminiFailureTests {

    @Autowired
    private TestRestTemplate restTemplate;

    @MockBean
    private GeminniCostService geminiCostService;

    @Test
    @SuppressWarnings("unchecked")
    void testGenerateSuccess() {
        Mockito.when(geminiCostService.generateWithFallback(Mockito.anyString(), Mockito.any()))
                .thenReturn(new GeminniCostService.GenerationResult("test-model", "I'm doing well!"));

        ResponseEntity<Map> response = restTemplate.getForEntity("/api/gemini/generate?prompt=Hello", Map.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("I'm doing well!", response.getBody().get("response"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testGenerateFailure() {
        Mockito.when(geminiCostService.generateWithFallback(Mockito.anyString(), Mockito.any()))
                .thenThrow(new RuntimeException("API unavailable"));

        ResponseEntity<Map> response = restTemplate.getForEntity("/api/gemini/generate?prompt=Hello", Map.class);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertNotNull(response.getBody());
        assertTrue(String.valueOf(response.getBody().get("error")).contains("Gemini API error"));
    }
}
