package com.example.geminitracker.controller;

import com.example.geminitracker.observability.PiiRedactor;
import com.example.geminitracker.service.EmailNotificationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/email")
public class EmailController {

    private final EmailNotificationService emailNotificationService;

    public EmailController(EmailNotificationService emailNotificationService) {
        this.emailNotificationService = emailNotificationService;
    }

    @PostMapping("/send")
    public ResponseEntity<Map<String, Object>> send(@RequestBody Map<String, Object> body) {
        String to = body == null || body.get("to") == null ? "" : String.valueOf(body.get("to"));
        String subject = body == null || body.get("subject") == null ? "" : String.valueOf(body.get("subject"));
        String message = body == null || body.get("body") == null ? "" : String.valueOf(body.get("body"));
        try {
            return ResponseEntity.ok(emailNotificationService.sendEmail(to, subject, message));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("sent", false, "error", PiiRedactor.redact(e.getMessage())));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .body(Map.of("sent", false, "error", PiiRedactor.redact(e.getMessage())));
        }
    }
}
