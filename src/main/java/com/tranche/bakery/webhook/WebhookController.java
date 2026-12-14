package com.tranche.bakery.webhook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

@RestController
@RequestMapping("/webhook")
@RequiredArgsConstructor
@Slf4j
public class WebhookController {

    private static final String SIGNATURE_PREFIX = "sha256=";

    @Value("${whatsapp.webhook.verify-token}")
    private String verifyToken;

    @Value("${whatsapp.webhook.app-secret:}")
    private String appSecret;

    private final WebhookHandler webhookHandler;
    private final ObjectMapper objectMapper;

    // Meta webhook verification handshake
    @GetMapping
    public ResponseEntity<String> verify(
            @RequestParam("hub.mode") String mode,
            @RequestParam("hub.verify_token") String token,
            @RequestParam("hub.challenge") String challenge) {

        if ("subscribe".equals(mode) && verifyToken.equals(token)) {
            log.info("Webhook verified successfully");
            return ResponseEntity.ok(challenge);
        }
        log.warn("Webhook verification failed: mode={}, token mismatch={}", mode, !verifyToken.equals(token));
        return ResponseEntity.status(403).body("Forbidden");
    }

    // Receive incoming messages from Meta
    @PostMapping
    public ResponseEntity<String> receive(@RequestBody byte[] body,
                                          @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature) {
        if (!validSignature(body, signature)) {
            log.warn("WhatsApp webhook signature rejected (secret configured={}, header present={})",
                    appSecret != null && !appSecret.isBlank(), signature != null);
            return ResponseEntity.status(403).body("Forbidden");
        }
        try {
            JsonNode payload = objectMapper.readTree(body);
            log.debug("Webhook payload received: {}", payload);
            webhookHandler.handle(payload);
        } catch (Exception e) {
            log.error("Error handling webhook payload", e);
        }
        // Always return 200 to Meta, even on errors, to avoid retries
        return ResponseEntity.ok("EVENT_RECEIVED");
    }

    // Meta signs the exact raw body with the App Secret: X-Hub-Signature-256: sha256=<hex>
    boolean validSignature(byte[] body, String header) {
        if (appSecret == null || appSecret.isBlank() || body == null || header == null) return false;
        String given = header.trim();
        if (!given.regionMatches(true, 0, SIGNATURE_PREFIX, 0, SIGNATURE_PREFIX.length())) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(appSecret.trim().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = HexFormat.of().formatHex(mac.doFinal(body)).getBytes(StandardCharsets.US_ASCII);
            byte[] actual = given.substring(SIGNATURE_PREFIX.length()).toLowerCase().getBytes(StandardCharsets.US_ASCII);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            log.warn("WhatsApp webhook signature check error: {}", e.getMessage());
            return false;
        }
    }
}
