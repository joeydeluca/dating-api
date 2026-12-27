package com.joe.dating.domain.lifecycle;

import com.joe.dating.email_sending.EmailSender;
import com.joe.dating.email_sending.UnsubscribeTokenService;
import org.junit.Test;
import static org.junit.Assert.*;

public class LifecycleServiceTest {
    private LifecycleService svc(boolean enabled, boolean lifecycle, String addr) {
        return new LifecycleService((org.springframework.jdbc.core.JdbcTemplate) null, null, enabled, lifecycle, addr, 8000, 2000);
    }

    @Test public void disabledByDefault_refusesSend() {
        LifecycleService s = svc(false, false, "");
        assertFalse(s.canSend());
        assertEquals(3, s.blockers().size());
        assertEquals(0, s.runOnce());
    }
    @Test public void noMailingAddress_blocksEvenWhenEnabled() {
        assertFalse(svc(true, true, "  ").canSend());
        assertTrue(svc(true, true, "1 Main St, Whitby ON").canSend());
    }
    @Test public void thresholds_pauseUnderMailgunCeilings() {
        assertFalse(LifecycleService.shouldPause(1000, 10, 0, 2, 0));
        assertTrue(LifecycleService.shouldPause(1000, 21, 0, 0, 0));   // bounce >2%
        assertTrue(LifecycleService.shouldPause(1000, 0, 2, 0, 0));    // 2 complaints/1000
        assertTrue(LifecycleService.shouldPause(10000, 0, 6, 0, 0));   // >0.05%
        assertTrue(LifecycleService.shouldPause(1000, 0, 0, 6, 0));    // unsub >0.5%
        assertTrue(LifecycleService.shouldPause(1000, 0, 0, 0, 51));   // blocks >5%
    }
    @Test public void templates_honestAndUtmAndFooter() {
        LifecycleService s = svc(true, true, "1 Main St, Whitby ON");
        String body = s.bodyFor("lifecycle-day3", "bob", 7);
        assertTrue(body.contains("7 new members"));
        assertTrue(body.contains("utm_campaign=lifecycle-day3"));
        assertTrue(body.contains("1 Main St"));
        assertFalse(body.toLowerCase().contains("liked you"));
        assertTrue(s.subjectFor("lifecycle-day7", "bob", 0).contains("free"));
    }
    @Test public void lifecycleToken_separateFromAlertToken() {
        UnsubscribeTokenService t = new UnsubscribeTokenService("s");
        assertTrue(t.isLifecycleValid(1L, t.lifecycleTokenFor(1L)));
        assertFalse(t.isLifecycleValid(1L, t.tokenFor(1L)));
        assertFalse(t.isValid(1L, t.lifecycleTokenFor(1L)));
    }
    @Test public void acceptsJdkProxyEmailSender() throws Exception {
        // MailgunEmailSender.sendEmail is @Async, so Spring exposes a JDK
        // proxy implementing only EmailSender. Injecting the concrete
        // class caused BeanNotOfRequiredType ($Proxy) and API 502 in prod.
        EmailSender proxy = (EmailSender) java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[]{EmailSender.class},
            (p, m, a) -> null);
        LifecycleService s = new LifecycleService(
            (org.springframework.jdbc.core.JdbcTemplate) null, proxy, false, false, "", 8000, 2000);
        assertFalse(s.canSend());
        assertEquals(EmailSender.class,
            LifecycleService.class.getConstructor(javax.sql.DataSource.class, EmailSender.class,
                boolean.class, boolean.class, String.class, int.class, int.class)
                .getParameterTypes()[1]);
    }
    @Test public void stepWhere_stopConditions() {
        LifecycleService s = svc(false, false, "");
        assertTrue(s.stepWhere("lifecycle-day7").contains("NOT EXISTS"));
        assertTrue(s.stepWhere("lifecycle-day14").contains("is_paid"));
        assertTrue(s.stepWhere("lifecycle-day30").contains("profile_views"));
    }
}
