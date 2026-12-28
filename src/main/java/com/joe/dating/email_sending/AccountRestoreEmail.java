package com.joe.dating.email_sending;

public class AccountRestoreEmail extends Email {
    private final String recipientEmail;
    private final String requestId;

    public AccountRestoreEmail(String requestId, String recipientEmail) {
        super(null);
        this.requestId = requestId;
        this.recipientEmail = recipientEmail;
    }

    @Override
    public String getRecipientEmailAddress() {
        return this.recipientEmail;
    }

    @Override
    public String getSubject() {
        return "Restore your Ugly Schmucks account";
    }

    @Override
    public String getHtml() {
        // Do not use ?restore= : S3 treats that query key as RestoreObject and returns 405.
        String link = "https://www.uglyschmucks.com/password-reset?requestId=" + requestId + "&closedAccount=1";
        StringBuilder sb = new StringBuilder();
        sb.append("Someone asked to restore a closed Ugly Schmucks account for this email address.");
        sb.append("<BR/>");
        sb.append("If that was you, set a password to restore the account:");
        sb.append("<BR/>");
        sb.append("<a href=\"" + link + "\">" + link + "</a>");
        sb.append("<BR/>");
        sb.append("If you did not ask for this, you can ignore this email.");
        return sb.toString();
    }

    public String getTemplateName() {
        return null;
    }

    @Override
    boolean isSubscribed() {
        return true;
    }
}
