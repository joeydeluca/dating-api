package com.joe.dating;

import com.joe.dating.domain.entitlement.PaywallDecision;
import com.joe.dating.domain.entitlement.PaywallService;
import com.joe.dating.domain.message.Message;
import com.joe.dating.domain.message.MessageRepository;
import com.joe.dating.domain.payment.Phase2Pricing;
import com.joe.dating.domain.payment.stripe.StripeCheckoutService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringRunner;

import static org.junit.Assert.*;

/**
 * Phase 2 integration on H2: Spring wiring for the new beans/flags
 * and the free-intro counting query against real rows.
 * Intro = conversation the user started; first replies don't count.
 */
@ActiveProfiles("test")
@RunWith(SpringRunner.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = {DatingApplication.class})
public class Phase2PaywallIntegrationTest {

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private MessageRepository messageRepository;
    @Autowired
    private PaywallService paywallService;
    @Autowired
    private Phase2Pricing phase2Pricing;
    @Autowired
    private StripeCheckoutService stripeCheckoutService;

    private User createUser(String suffix) {
        User user = new User();
        user.setEmail("phase2-" + suffix + "@test.local");
        user.setUsername("phase2" + suffix);
        user.setPassword("x");
        user.setIsPaid(false);
        return userRepository.save(user);
    }

    private void send(User from, User to, String text) {
        Message message = new Message();
        message.setFromUser(from);
        message.setToUser(to);
        message.setSubject("");
        message.setMessage(text);
        messageRepository.save(message);
    }

    @Test
    public void flagsDefaultOff_pricingAndStripe_paywallOn() {
        assertTrue(paywallService.isEnabled());
        assertEquals(1, paywallService.getFreeIntroLimit());
        assertFalse(phase2Pricing.isEnabled());
        assertFalse(stripeCheckoutService.isEnabled());
        assertFalse(stripeCheckoutService.isCheckoutConfigured());
    }

    @Test
    public void freeIntroCounting_introCounts_replyDoesNot() {
        User me = createUser("me");
        User introTarget = createUser("intro");
        User inboundSender = createUser("inbound");
        User freshTarget = createUser("fresh");

        assertEquals(0, paywallService.freeIntrosUsed(me.getId()));
        assertTrue(paywallService.checkSend(me.getId(), introTarget.getId(), false).isAllowed());

        // I start a conversation: 1 intro used.
        send(me, introTarget, "hi");
        assertEquals(1, paywallService.freeIntrosUsed(me.getId()));

        // Continuing with them: paywall.
        PaywallDecision cont = paywallService.checkSend(me.getId(), introTarget.getId(), false);
        assertFalse(cont.isAllowed());
        assertEquals(PaywallDecision.Reason.CONTINUE_CONVERSATION, cont.getReason());

        // Intro to someone new: paywall (limit reached).
        PaywallDecision intro = paywallService.checkSend(me.getId(), freshTarget.getId(), false);
        assertFalse(intro.isAllowed());
        assertEquals(PaywallDecision.Reason.FREE_INTRO_LIMIT_REACHED, intro.getReason());

        // Someone messages me first: my first reply is free and does
        // not change the intro count.
        send(inboundSender, me, "hello you");
        PaywallDecision reply = paywallService.checkSend(me.getId(), inboundSender.getId(), false);
        assertTrue(reply.isAllowed());
        assertEquals(PaywallDecision.Reason.FREE_REPLY, reply.getReason());
        send(me, inboundSender, "hi back");
        assertEquals(1, paywallService.freeIntrosUsed(me.getId()));

        // Second reply: paywall. Paid: always allowed.
        assertFalse(paywallService.checkSend(me.getId(), inboundSender.getId(), false).isAllowed());
        assertTrue(paywallService.checkSend(me.getId(), inboundSender.getId(), true).isAllowed());
    }
}
