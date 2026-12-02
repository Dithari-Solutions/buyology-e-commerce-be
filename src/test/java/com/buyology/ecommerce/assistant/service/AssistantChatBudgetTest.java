package com.buyology.ecommerce.assistant.service;

import com.anthropic.client.AnthropicClient;
import com.buyology.ecommerce.assistant.domain.AssistantConversation;
import com.buyology.ecommerce.assistant.dto.AssistantChatRequest;
import com.buyology.ecommerce.assistant.dto.AssistantChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The budget is only worth anything if it sits in front of the model call, and customers only stay
 * unaffected if refusing them looks like a reply. The client is a mock, so nothing here can reach
 * the model provider, whichever way the code under test goes.
 */
class AssistantChatBudgetTest {

    private final AssistantConversationStore store = mock(AssistantConversationStore.class);
    private final AssistantCatalogService catalog = mock(AssistantCatalogService.class);
    private final AssistantDailyBudget budget = mock(AssistantDailyBudget.class);
    private final AnthropicClient client = mock(AnthropicClient.class);
    private final AssistantConversation conversation = new AssistantConversation();
    private final AssistantService service = new AssistantService(store, catalog,
            mock(AssistantCompanyService.class), budget, "", "test-model", true, 45);

    @BeforeEach
    void wire() {
        ReflectionTestUtils.setField(service, "client", client);
        ReflectionTestUtils.setField(conversation, "id", UUID.randomUUID());
        conversation.setLanguage("EN");
        when(store.resolve(any(), any())).thenReturn(conversation);
        when(store.history(any())).thenReturn(List.of());
    }

    private AssistantChatResponse send() {
        AssistantChatRequest request = new AssistantChatRequest();
        request.setMessage("Do you sell laptops?");
        return service.chat(request, null);
    }

    @Test
    void withTheBudgetSpentNothingIsPaidFor() {
        when(budget.tryConsume()).thenReturn(false);

        send();

        verifyNoInteractions(client);
        verifyNoInteractions(catalog);
    }

    @Test
    void theCustomerGetsAnOrdinaryReplyOfferingSupport() {
        when(budget.tryConsume()).thenReturn(false);

        AssistantChatResponse response = send();

        assertThat(response.reply()).isEqualTo(AssistantService.BUSY_REPLIES.get("EN"));
        assertThat(response.conversationId()).as("clients store this for the next message").isEqualTo(conversation.getId());
        assertThat(response.inScope()).isTrue();
        assertThat(response.escalate()).as("shows the contact-support button").isTrue();
        assertThat(response.products()).isEmpty();
    }

    @Test
    void bothTurnsStayOnTheTranscript() {
        when(budget.tryConsume()).thenReturn(false);

        send();

        verify(store).recordCustomerTurn(conversation, "Do you sell laptops?");
        verify(store).recordAssistantTurn(conversation, AssistantService.BUSY_REPLIES.get("EN"), true, List.of());
    }

    @ParameterizedTest
    @CsvSource({"AR, AR", "AZ, AZ", "EN, EN", "FR, EN"})
    void theReplyIsInTheCustomersLanguage(String language, String expected) {
        when(budget.tryConsume()).thenReturn(false);
        conversation.setLanguage(language);

        assertThat(send().reply()).isEqualTo(AssistantService.BUSY_REPLIES.get(expected));
    }

    @Test
    void withinBudgetTheTurnGoesToTheModel() {
        when(budget.tryConsume()).thenReturn(true);

        // The mock client has nothing to return, so this ends on the existing fallback reply.
        AssistantChatResponse response = send();

        verify(client).messages();
        verify(store, never()).recordAssistantTurn(conversation, AssistantService.BUSY_REPLIES.get("EN"), true, List.of());
        assertThat(response.reply()).isEqualTo(AssistantService.FALLBACK_REPLY);
        verify(store).recordAssistantTurn(eq(conversation), eq(AssistantService.FALLBACK_REPLY), eq(true), eq(List.of()));
    }
}
