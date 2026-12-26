package com.joe.dating.domain.entitlement;

import com.joe.dating.domain.message.MessageRepository;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class PaywallServiceTest {

    private MessageRepository messageRepository;
    private PaywallService service; // enabled, 1 free intro

    @Before
    public void setup() {
        messageRepository = mock(MessageRepository.class);
        service = new PaywallService(messageRepository, true, 1);
        when(messageRepository.countByFromUserIdAndToUserId(anyLong(), anyLong())).thenReturn(0L);
        when(messageRepository.countFreeIntrosUsed(anyLong())).thenReturn(0L);
    }

    @Test
    public void paidMember_unlimited_evenAfterMessagingRecipient() {
        when(messageRepository.countByFromUserIdAndToUserId(1L, 2L)).thenReturn(50L);
        PaywallDecision d = service.checkSend(1L, 2L, true);
        assertTrue(d.isAllowed());
        assertEquals(PaywallDecision.Reason.PAID, d.getReason());
    }

    @Test
    public void freeMember_firstIntro_allowed() {
        PaywallDecision d = service.checkSend(1L, 2L, false);
        assertTrue(d.isAllowed());
        assertEquals(PaywallDecision.Reason.FREE_INTRO, d.getReason());
        assertEquals(1, d.getFreeIntrosRemaining());
    }

    @Test
    public void freeMember_secondMessageToSamePerson_paywalledContinue() {
        when(messageRepository.countByFromUserIdAndToUserId(1L, 2L)).thenReturn(1L);
        when(messageRepository.countFreeIntrosUsed(1L)).thenReturn(1L);
        PaywallDecision d = service.checkSend(1L, 2L, false);
        assertFalse(d.isAllowed());
        assertEquals(PaywallDecision.Reason.CONTINUE_CONVERSATION, d.getReason());
    }

    @Test
    public void freeMember_introUsed_introToNewPerson_paywalled() {
        when(messageRepository.countFreeIntrosUsed(1L)).thenReturn(1L);
        PaywallDecision d = service.checkSend(1L, 3L, false);
        assertFalse(d.isAllowed());
        assertEquals(PaywallDecision.Reason.FREE_INTRO_LIMIT_REACHED, d.getReason());
        assertEquals(0, d.getFreeIntrosRemaining());
    }

    @Test
    public void freeMember_firstReplyToInbound_allowedEvenAfterIntroUsed() {
        // Recipient 2 messaged user 1 first; user 1 already used their
        // intro elsewhere. Replying is free and consumes no intro.
        when(messageRepository.countByFromUserIdAndToUserId(2L, 1L)).thenReturn(1L);
        when(messageRepository.countFreeIntrosUsed(1L)).thenReturn(1L);
        PaywallDecision d = service.checkSend(1L, 2L, false);
        assertTrue(d.isAllowed());
        assertEquals(PaywallDecision.Reason.FREE_REPLY, d.getReason());
    }

    @Test
    public void freeMember_secondReply_paywalledContinue() {
        when(messageRepository.countByFromUserIdAndToUserId(2L, 1L)).thenReturn(2L);
        when(messageRepository.countByFromUserIdAndToUserId(1L, 2L)).thenReturn(1L);
        PaywallDecision d = service.checkSend(1L, 2L, false);
        assertFalse(d.isAllowed());
        assertEquals(PaywallDecision.Reason.CONTINUE_CONVERSATION, d.getReason());
    }

    @Test
    public void freeIntroLimit_isConfigurable() {
        PaywallService generous = new PaywallService(messageRepository, true, 3);
        when(messageRepository.countFreeIntrosUsed(1L)).thenReturn(2L);
        assertTrue(generous.checkSend(1L, 9L, false).isAllowed());
        when(messageRepository.countFreeIntrosUsed(1L)).thenReturn(3L);
        assertFalse(generous.checkSend(1L, 9L, false).isAllowed());
    }

    @Test
    public void paywallDisabled_legacyUnpaidBlocked_paidStillAllowed() {
        PaywallService disabled = new PaywallService(messageRepository, false, 1);
        PaywallDecision free = disabled.checkSend(1L, 2L, false);
        assertFalse(free.isAllowed());
        assertEquals(PaywallDecision.Reason.LEGACY_UNPAID_BLOCKED, free.getReason());
        assertTrue(disabled.checkSend(1L, 2L, true).isAllowed());
    }
}
