package com.joe.dating.email_sending;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

@Component
public class MailgunEmailSender implements EmailSender {
    private final Logger logger = LoggerFactory.getLogger(MailgunEmailSender.class);
    private String url;
    private String from;
    private String apiKey;
    private final Boolean isEmailEnabled;
    private final String replyTo;
    private final String apiBaseUrl;
    private final UnsubscribeTokenService unsubscribeTokens;

    public MailgunEmailSender(
            @Value("${email.mailgun.url}") String url,
            @Value("${email.mailgun.from}") String from,
            @Value("${email.mailgun.api-key}") String apiKey,
            @Value("${email.sending-enabled}") Boolean isEmailEnabled,
            @Value("${email.reply-to:info@uglyschmucks.com}") String replyTo,
            @Value("${email.api-base-url:https://d2vsxmtba5ou2b.cloudfront.net}") String apiBaseUrl,
            UnsubscribeTokenService unsubscribeTokens) {
        this.from = from;
        this.apiKey = apiKey;
        this.url = url;
        this.isEmailEnabled = isEmailEnabled;
        this.replyTo = replyTo;
        this.apiBaseUrl = apiBaseUrl;
        this.unsubscribeTokens = unsubscribeTokens;
    }

    @Async
    @Override
    public void sendEmail(Email email) {
        logger.info("Sending email. type=" + email.getClass().getSimpleName() + ";email="+email.getRecipientEmailAddress());


        if(!isEmailEnabled) {
            logger.info("Email sending is not enabled. email=" + email.getRecipientEmailAddress());
            return;
        }

        if(!email.isSubscribed()) {
            logger.info(email.getClass().getSimpleName() + " is not enabled for " + email.getRecipientEmailAddress());
            return;
        }

        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("from", from);
        params.add("to", email.getRecipientEmailAddress());
        params.add("subject", email.getSubject());
        params.add("html", email.getHtml());
        params.add("text", email.getText());
        params.add("h:Reply-To", replyTo);
        params.add("o:tag", email.getTag());
        params.add("o:tracking-opens", "yes");
        // Legacy Mailgun plan has no HTTPS click tracking: rewritten links are
        // http://email.mg.uglyschmucks.com/... and browsers flag them insecure.
        // Keep links direct (https) until HTTPS tracking is available.
        params.add("o:tracking-clicks", "no");
        if (email.isAlert() && email.getRecipientUserId() != null) {
            String unsub = email.isLifecycle()
                ? apiBaseUrl + "/api/email/unsubscribe-lifecycle?userId=" + email.getRecipientUserId()
                    + "&token=" + unsubscribeTokens.lifecycleTokenFor(email.getRecipientUserId())
                : apiBaseUrl + "/api/email/unsubscribe?userId=" + email.getRecipientUserId()
                    + "&token=" + unsubscribeTokens.tokenFor(email.getRecipientUserId());
            params.add("h:List-Unsubscribe", "<" + unsub + ">, <https://www.uglyschmucks.com/settings>");
            params.add("h:List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        HttpEntity<MultiValueMap<String, String>> httpEntity = new HttpEntity<>(params, headers);

        ResponseEntity response = new  RestTemplateBuilder().basicAuthorization("api", apiKey).build()
                .postForEntity(url, httpEntity, String.class);

        if(!response.getStatusCode().is2xxSuccessful()) {
            logger.error("Failed to send email with Mailgun:" + response.getStatusCode());
        }
        else {
            logger.info("Email sent. type=" + email.getClass().getSimpleName() + ";email="+email.getRecipientEmailAddress());
        }
    }

}
