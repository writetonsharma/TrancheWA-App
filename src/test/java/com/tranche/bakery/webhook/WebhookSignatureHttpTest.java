package com.tranche.bakery.webhook;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.tranche.bakery.FlowScenarioBase;

/** Through the real security chain and message converters: raw JSON body, no CSRF, signature enforced. */
@AutoConfigureMockMvc
class WebhookSignatureHttpTest extends FlowScenarioBase {

    private static final String BODY = "{\"object\":\"whatsapp_business_account\",\"entry\":[]}";

    @Autowired MockMvc mvc;

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void signedPostIsAccepted() throws Exception {
        mvc.perform(post("/webhook").contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .header("X-Hub-Signature-256", sign(BODY, "test-app-secret")))
                .andExpect(status().isOk())
                .andExpect(content().string("EVENT_RECEIVED"));
    }

    @Test
    void unsignedOrWronglySignedPostIsRejected() throws Exception {
        mvc.perform(post("/webhook").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mvc.perform(post("/webhook").contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .header("X-Hub-Signature-256", sign(BODY, "not-the-secret")))
                .andExpect(status().isForbidden());
    }
}
