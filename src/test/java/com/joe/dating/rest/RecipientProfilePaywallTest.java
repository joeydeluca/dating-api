package com.joe.dating.rest;

import com.joe.dating.common.GlobalExceptionHandler;
import com.joe.dating.common.PaywallException;
import com.joe.dating.domain.block.BlockService;
import com.joe.dating.domain.entitlement.PaywallDecision;
import com.joe.dating.domain.entitlement.PaywallService;
import com.joe.dating.domain.favorite.FavoriteRepository;
import com.joe.dating.domain.flirt.FlirtRepository;
import com.joe.dating.domain.message.Message;
import com.joe.dating.domain.message.MessageRepository;
import com.joe.dating.domain.profileview.ProfileViewRepository;
import com.joe.dating.domain.recipientprofile.RecipientProfileService;
import com.joe.dating.domain.report.ReportService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.email_sending.EmailSender;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;
import freemarker.template.Configuration;
import org.junit.Before;
import org.junit.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class RecipientProfilePaywallTest {

    private MessageRepository messageRepository;
    private UserService userService;
    private RecipientProfileResource resource;
    private User sender;
    private User recipient;

    @Before
    public void setup() {
        AuthService authService = mock(AuthService.class);
        AuthContext ctx = new AuthContext();
        ctx.setUserId(1L);
        ctx.setPaid(false); // JWT claim says unpaid...
        when(authService.verifyToken("token")).thenReturn(ctx);

        sender = new User(1L);
        sender.setUsername("sender");
        sender.setIsPaid(false); // ...and so does the DB row
        recipient = new User(2L);
        recipient.setUsername("recipient");

        userService = mock(UserService.class);
        when(userService.findOne(1L)).thenReturn(sender);
        // Entitlement follows the DB flag unless a test overrides it
        // (expired period: flag Y, entitled false).
        when(userService.isPaidEntitled(sender)).thenAnswer(inv -> sender.isPaid());
        when(userService.findOne(2L)).thenReturn(recipient);

        messageRepository = mock(MessageRepository.class);
        when(messageRepository.countByFromUserIdAndToUserId(anyLong(), anyLong())).thenReturn(0L);
        when(messageRepository.countFreeIntrosUsed(anyLong())).thenReturn(0L);

        resource = new RecipientProfileResource(
                mock(RecipientProfileService.class), authService,
                mock(FlirtRepository.class), mock(FavoriteRepository.class),
                userService, messageRepository, mock(ProfileViewRepository.class),
                mock(EmailSender.class), mock(Configuration.class),
                mock(BlockService.class), mock(ReportService.class),
                new RateLimiter(), new PaywallService(messageRepository, true, 1));
    }

    @Test
    public void freeMember_canSendFirstIntro() {
        ResponseEntity<Message> response = resource.sendMessage("token", 2L, "hi there");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        verify(messageRepository).save(any(Message.class));
    }

    @Test
    public void freeMember_continuingConversation_throwsPaywallWithReason() {
        when(messageRepository.countByFromUserIdAndToUserId(1L, 2L)).thenReturn(1L);
        when(messageRepository.countFreeIntrosUsed(1L)).thenReturn(1L);
        try {
            resource.sendMessage("token", 2L, "second message");
            fail("expected PaywallException");
        } catch (PaywallException e) {
            assertEquals(PaywallDecision.Reason.CONTINUE_CONVERSATION, e.getDecision().getReason());
            assertEquals(Long.valueOf(2L), e.getRecipientUserId());
        }
        verify(messageRepository, never()).save(any(Message.class));
    }

    @Test
    public void dbPaidStatusWinsOverStaleJwtClaim() {
        // Newly paid member whose 30-day token still says unpaid.
        sender.setIsPaid(true);
        when(messageRepository.countByFromUserIdAndToUserId(1L, 2L)).thenReturn(5L);
        ResponseEntity<Message> response = resource.sendMessage("token", 2L, "paid now");
        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    public void freeMember_canMarkReceivedMessagesAsRead() {
        Message incoming = new Message();
        incoming.setId(10L);
        when(messageRepository.findByFromUserIdAndToUserId(2L, 1L))
                .thenReturn(Collections.singletonList(incoming));
        ResponseEntity<Void> response = resource.markMessagesAsRead("token", 2L);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(incoming.getReadDate());
    }

    @Test
    public void entitlementEndpoint_reportsFreeIntroState() {
        EntitlementDto dto = resource.entitlement("token").getBody();
        assertFalse(dto.isPaid());
        assertTrue(dto.isPaywallEnabled());
        assertEquals(1, dto.getFreeIntroLimit());
        assertEquals(1, dto.getFreeIntrosRemaining());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void paywallException_mapsToStructured402() {
        PaywallDecision decision = new PaywallDecision(false,
                PaywallDecision.Reason.CONTINUE_CONVERSATION, 1, 1);
        ResponseEntity response = new GlobalExceptionHandler()
                .paywall(new PaywallException(decision, 2L));
        assertEquals(HttpStatus.PAYMENT_REQUIRED, response.getStatusCode());
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertEquals("PAYWALL", body.get("error"));
        assertEquals("CONTINUE_CONVERSATION", body.get("reason"));
        assertEquals(2L, body.get("recipientUserId"));
        assertEquals("/upgrade", body.get("upgradePath"));
        assertEquals(0L, body.get("freeIntrosRemaining"));
    }
}
