package com.tranche.bakery.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class WebhookControllerTest {
    private static final String SECRET = "test-app-secret";
    private static final byte[] BODY =
            "{\"entry\":[{\"changes\":[{\"value\":{\"messages\":[{\"from\":\"919000000001\",\"text\":{\"body\":\"hi \u20b9\"}}]}}]}]}"
                    .getBytes(StandardCharsets.UTF_8);

    private final WebhookHandler handler = mock(WebhookHandler.class);
    private final WebhookController controller = new WebhookController(handler, new ObjectMapper());

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(controller, "appSecret", SECRET);
    }

    private static String sign(byte[] body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    @Test
    void validSignature_isHandled() throws Exception {
        ResponseEntity<String> r = controller.receive(BODY, sign(BODY, SECRET));
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        verify(handler).handle(any(JsonNode.class));
    }

    @Test
    void uppercaseHexSignature_isAccepted() throws Exception {
        String sig = sign(BODY, SECRET);
        ResponseEntity<String> r = controller.receive(BODY, "sha256=" + sig.substring(7).toUpperCase());
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        verify(handler).handle(any(JsonNode.class));
    }

    @Test
    void wrongSecret_isRejected() throws Exception {
        ResponseEntity<String> r = controller.receive(BODY, sign(BODY, "someone-else"));
        assertThat(r.getStatusCode().value()).isEqualTo(403);
        verify(handler, never()).handle(any());
    }

    @Test
    void tamperedBody_isRejected() throws Exception {
        String sig = sign(BODY, SECRET);
        byte[] forged = new String(BODY, StandardCharsets.UTF_8).replace("919000000001", "919000000002")
                .getBytes(StandardCharsets.UTF_8);
        ResponseEntity<String> r = controller.receive(forged, sig);
        assertThat(r.getStatusCode().value()).isEqualTo(403);
        verify(handler, never()).handle(any());
    }

    @Test
    void missingOrMalformedHeader_isRejected() throws Exception {
        String hex = sign(BODY, SECRET).substring(7);
        assertThat(controller.receive(BODY, null).getStatusCode().value()).isEqualTo(403);
        assertThat(controller.receive(BODY, "").getStatusCode().value()).isEqualTo(403);
        assertThat(controller.receive(BODY, hex).getStatusCode().value()).isEqualTo(403);
        assertThat(controller.receive(BODY, "sha1=" + hex).getStatusCode().value()).isEqualTo(403);
        verify(handler, never()).handle(any());
    }

    @Test
    void noSecretConfigured_rejectsEverything() throws Exception {
        ReflectionTestUtils.setField(controller, "appSecret", "");
        ResponseEntity<String> r = controller.receive(BODY, sign(BODY, SECRET));
        assertThat(r.getStatusCode().value()).isEqualTo(403);
        verify(handler, never()).handle(any());
    }
}
