package com.joe.dating.domain.analytics;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class GaPurchaseTrackerTest {
    private HttpServer server;
    private GaPurchaseTracker tracker;
    private final AtomicInteger hits = new AtomicInteger();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private volatile int responseCode = 204;
    private volatile long delayMs = 0;

    @Before
    public void setup() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:ga" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mp/collect", ex -> {
            hits.incrementAndGet();
            try (InputStream in = ex.getRequestBody()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                lastBody.set(new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
            if (delayMs > 0) { try { Thread.sleep(delayMs); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
            ex.sendResponseHeaders(responseCode, -1);
            ex.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mp/collect";
        // Direct executor = synchronous send, deterministic assertions.
        tracker = new GaPurchaseTracker(jdbc, "G-TEST", "secret", url, Executors.newSingleThreadExecutor());
        tracker.init();
        // swap to same-thread by waiting: single thread executor is async, poll below
    }

    @After
    public void teardown() { if (server != null) server.stop(0); }

    private void awaitHits(int expected) throws Exception {
        for (int i = 0; i < 50 && hits.get() < expected; i++) Thread.sleep(100);
    }

    @Test
    public void purchase_sendsOnce_duplicateIpnIgnored() throws Exception {
        Map<String, String> attr = new HashMap<>();
        attr.put("utm_source", "bing"); attr.put("utm_medium", "organic");
        attr.put("paywall_trigger", "ai_profile");
        tracker.recordAttribution(7L, attr);

        tracker.purchaseSubscription(7L, 19.99, "USD", "TXN1", "2", "1 Month Membership", 1, false);
        awaitHits(1);
        assertEquals(1, hits.get());
        String body = lastBody.get();
        assertTrue(body, body.contains("\"name\":\"purchase\""));
        assertTrue(body, body.contains("\"transaction_id\":\"TXN1\""));
        assertTrue(body, body.contains("\"value\":19.99"));
        assertTrue(body, body.contains("\"trigger\":\"ai_profile\""));
        assertTrue(body, body.contains("\"acquisition_source\":\"bing\""));
        assertTrue(body, body.contains("\"user_id\":\"7\""));
        assertFalse(body, body.contains("@"));

        tracker.purchaseSubscription(7L, 19.99, "USD", "TXN1", "2", "1 Month Membership", 1, false);
        Thread.sleep(300);
        assertEquals("duplicate txn must not resend", 1, hits.get());
    }

    @Test
    public void purchase_usesRealGaClientAndSessionIds() throws Exception {
        Map<String, String> attr = new HashMap<>();
        attr.put("utm_source", "x"); attr.put("utm_medium", "social");
        attr.put("paywall_trigger", "message_limit");
        attr.put("ga_client_id", "123456789.987654321");
        attr.put("ga_session_id", "1767000000");
        tracker.recordAttribution(8L, attr);
        // Latest session wins on re-post (checkout after signup).
        Map<String, String> attr2 = new HashMap<>();
        attr2.put("ga_client_id", "123456789.987654321");
        attr2.put("ga_session_id", "1767001111");
        attr2.put("paywall_trigger", "upgrade_page");
        tracker.recordAttribution(8L, attr2);

        tracker.purchaseSubscription(8L, 49.99, "USD", "TXN2", "3", "3 Month Membership", 3, false);
        awaitHits(1);
        String body = lastBody.get();
        assertTrue(body, body.contains("\"client_id\":\"123456789.987654321\""));
        assertTrue(body, body.contains("\"session_id\":1767001111"));
        assertTrue(body, body.contains("\"engagement_time_msec\":1000"));
        assertTrue(body, body.contains("\"trigger\":\"upgrade_page\""));
        assertTrue(body, body.contains("\"acquisition_source\":\"x\""));
        assertFalse(body, body.contains("server.8"));
    }

    @Test
    public void purchase_withoutGaIds_fallsBackToInventedClientId() throws Exception {
        tracker.purchaseSubscription(9L, 19.99, "USD", "TXN3", "2", "1 Month Membership", 1, false);
        awaitHits(1);
        String body = lastBody.get();
        assertTrue(body, body.contains("\"client_id\":\"server.9\""));
        assertTrue(body, body.contains("\"trigger\":\"unknown\""));
        assertTrue(body, body.contains("\"engagement_time_msec\":1000"));
    }

    @Test
    public void recurringRenewal_withoutAttribution_labelledHonestly() throws Exception {
        tracker.purchaseSubscription(10L, 19.99, "USD", "TXN4", "2", "1 Month Membership", 1, true);
        awaitHits(1);
        String body = lastBody.get();
        assertTrue(body, body.contains("\"trigger\":\"recurring_renewal\""));
        assertTrue(body, body.contains("\"recurring\":\"yes\""));
        assertFalse(body, body.contains("session_id"));
    }

    @Test
    public void refund_andProfileFix_send() throws Exception {
        tracker.purchaseProfileFix(9.99, "USD", "PF1");
        tracker.refund(7L, -19.99, "USD", "REF1", "membership", "Membership");
        awaitHits(2);
        assertEquals(2, hits.get());
        assertTrue(lastBody.get(), lastBody.get().contains("\"name\":\"refund\""));
        assertTrue(lastBody.get(), lastBody.get().contains("\"value\":19.99"));
    }

    @Test
    public void gaFailure_releasesClaimForRetry() throws Exception {
        responseCode = 500;
        tracker.purchaseSubscription(7L, 19.99, "USD", "TXN9", "2", "1 Month Membership", 1, true);
        awaitHits(1);
        Thread.sleep(300);
        responseCode = 204;
        tracker.purchaseSubscription(7L, 19.99, "USD", "TXN9", "2", "1 Month Membership", 1, true);
        awaitHits(2);
        assertEquals(2, hits.get());
        assertTrue(lastBody.get(), lastBody.get().contains("\"recurring\":\"yes\""));
    }

    @Test
    public void noSecret_isNoOp() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:ga2" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        GaPurchaseTracker unconfigured = new GaPurchaseTracker(new JdbcTemplate(ds),
                "G-TEST", "", "http://127.0.0.1:1/mp/collect", Executors.newSingleThreadExecutor());
        unconfigured.init();
        unconfigured.purchaseSubscription(7L, 19.99, "USD", "TXNX", "2", "1 Month Membership", 1, false);
        Thread.sleep(200);
        assertEquals(0, hits.get());
    }
}
