package com.joe.dating.email_sending;

/** Marketing/lifecycle mail. Only ever constructed for opted-in users. */
public class LifecycleEmail extends Email {
    private final String to;
    private final String subject;
    private final String html;
    private final Long userId;
    private final String tag;

    public LifecycleEmail(String to, String subject, String html, Long userId, String tag) {
        super(null);
        this.to = to; this.subject = subject; this.html = html;
        this.userId = userId; this.tag = tag;
    }
    @Override String getRecipientEmailAddress() { return to; }
    @Override String getSubject() { return subject; }
    @Override String getHtml() { return html; }
    @Override boolean isSubscribed() { return true; }
    @Override String getTemplateName() { return null; }
    @Override boolean isAlert() { return true; }
    @Override boolean isLifecycle() { return true; }
    @Override String getTag() { return tag; }
    @Override Long getRecipientUserId() { return userId; }
}
