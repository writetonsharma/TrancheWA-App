package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.Objects;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.tranche.bakery.FlowScenarioBase;
import com.tranche.bakery.whatsapp.SendOutcome;

class PinRequestFlowTest extends FlowScenarioBase {

    @Autowired PinRequestService pinRequests;

    @Test
    void adminRequestOpensThePinPromptAndTheSharedLocationIsSaved() {
        doReturn(SendOutcome.SENT).when(whatsAppClient).sendButtons(any(), any(), any());

        assertThat(pinRequests.request(customer)).isEqualTo(PinRequestService.Result.SENT);
        reloadConversation();
        assertState("PIN_UPDATE");

        sendLocation("28.500000", "77.200000");
        var saved = customerRepository.findById(Objects.requireNonNull(customer.getId())).orElseThrow();
        assertThat(saved.getLocationLat()).isEqualByComparingTo("28.500000");
        assertThat(saved.getLocationLng()).isEqualByComparingTo("77.200000");
    }

    @Test
    void aChatPaymentInProgressIsNotInterrupted() {
        conversation.setState("PAYMENT_PENDING");
        conversationRepository.save(conversation);

        assertThat(pinRequests.request(customer)).isEqualTo(PinRequestService.Result.BUSY);
        reloadConversation();
        assertState("PAYMENT_PENDING");
        verify(whatsAppClient, never()).sendButtons(any(), any(), any());
    }

    @Test
    void anUnsentRequestLeavesTheConversationAlone() {
        doReturn(SendOutcome.FAILED).when(whatsAppClient).sendButtons(any(), any(), any());

        assertThat(pinRequests.request(customer)).isEqualTo(PinRequestService.Result.NOT_SENT);
        reloadConversation();
        assertState("IDLE");
    }
}
