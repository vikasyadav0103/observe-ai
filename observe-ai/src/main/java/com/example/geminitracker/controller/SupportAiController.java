package com.example.geminitracker.controller;

import com.example.geminitracker.service.SupportAiService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Track 4 endpoints: /ask, /rag, /agent.
 * Accepts both GET (query params) and POST (JSON body) for easy curl/traffic testing.
 */
@RestController
public class SupportAiController {

    private final SupportAiService supportAiService;

    public SupportAiController(SupportAiService supportAiService) {
        this.supportAiService = supportAiService;
    }

    @GetMapping("/ask")
    public ResponseEntity<Map<String, Object>> askGet(
            @RequestParam("query") String query,
            @RequestParam(value = "model", required = false) String model,
            @RequestParam(value = "prompt_version", defaultValue = "v1") String promptVersion,
            @RequestParam(value = "simulate", defaultValue = "none") String simulate) {
        return ResponseEntity.ok(supportAiService.ask(query, model, promptVersion, simulate));
    }

    @PostMapping("/ask")
    public ResponseEntity<Map<String, Object>> askPost(@RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(supportAiService.ask(
                str(body, "query", str(body, "prompt", "")),
                str(body, "model", null),
                str(body, "prompt_version", "v1"),
                str(body, "simulate", "none")));
    }

    @GetMapping("/rag")
    public ResponseEntity<Map<String, Object>> ragGet(
            @RequestParam("query") String query,
            @RequestParam(value = "model", required = false) String model,
            @RequestParam(value = "prompt_version", defaultValue = "v1") String promptVersion,
            @RequestParam(value = "simulate", defaultValue = "none") String simulate) {
        return ResponseEntity.ok(supportAiService.rag(query, model, promptVersion, simulate));
    }

    @PostMapping("/rag")
    public ResponseEntity<Map<String, Object>> ragPost(@RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(supportAiService.rag(
                str(body, "query", str(body, "prompt", "")),
                str(body, "model", null),
                str(body, "prompt_version", "v1"),
                str(body, "simulate", "none")));
    }

    @GetMapping("/agent")
    public ResponseEntity<Map<String, Object>> agentGet(
            @RequestParam("query") String query,
            @RequestParam(value = "model", required = false) String model,
            @RequestParam(value = "prompt_version", defaultValue = "v1") String promptVersion,
            @RequestParam(value = "simulate", defaultValue = "none") String simulate) {
        return ResponseEntity.ok(supportAiService.agent(query, model, promptVersion, simulate));
    }

    @PostMapping("/agent")
    public ResponseEntity<Map<String, Object>> agentPost(@RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(supportAiService.agent(
                str(body, "query", str(body, "prompt", "")),
                str(body, "model", null),
                str(body, "prompt_version", "v1"),
                str(body, "simulate", "none")));
    }

    private static String str(Map<String, Object> body, String key, String fallback) {
        if (body == null || !body.containsKey(key) || body.get(key) == null) {
            return fallback;
        }
        return String.valueOf(body.get(key));
    }
}
