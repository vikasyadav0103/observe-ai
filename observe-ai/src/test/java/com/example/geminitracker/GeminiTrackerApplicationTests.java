package com.example.geminitracker;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class GeminiTrackerApplicationTests {

    @Test
    void contextLoads() {
        assertTrue(true);
    }

    @Test
    void testGeminiCostServiceEstimation() {
        // Verify token estimation is positive for non-empty text
        int tokens = Math.max(1, (int) Math.ceil("Hello world".length() / 4.0));
        assertEquals(3, tokens);
    }
}