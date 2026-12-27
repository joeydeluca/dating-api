package com.joe.dating.email_sending;

import freemarker.template.Configuration;
import freemarker.template.Template;

import java.io.StringWriter;
import java.util.Map;

public abstract class Email {
    private final Configuration freemarkerConfiguration;

    public Email(Configuration freemarkerConfiguration) {
        this.freemarkerConfiguration = freemarkerConfiguration;
    }

    abstract String getRecipientEmailAddress();
    abstract String getSubject();
    abstract String getHtml();
    abstract boolean isSubscribed();
    abstract String getTemplateName();
    /** Alert/notification mail gets List-Unsubscribe; transactional (reset/support) does not. */
    boolean isAlert() { return false; }
    boolean isLifecycle() { return false; }
    String getTag() { return getClass().getSimpleName(); }
    Long getRecipientUserId() { return null; }
    String getText() {
        String html = getHtml();
        String text = html.replaceAll("(?is)<style.*?</style>", " ")
            .replaceAll("(?i)<br\\s*/?>", "\n")
            .replaceAll("(?i)</(p|div|tr|h[1-6])>", "\n")
            .replaceAll("<[^>]+>", " ")
            .replace("&nbsp;", " ").replace("&amp;", "&")
            .replaceAll("[ \t]+", " ").replaceAll("\\n\\s*\\n+", "\n\n").trim();
        return text;
    }

    protected String getHtml(Map<String, Object> params) {
        try {
            Template template = freemarkerConfiguration.getTemplate(getTemplateName());
            StringWriter stringWriter = new StringWriter();
            template.process(params, stringWriter);
            String content = stringWriter.toString();
            stringWriter.close();
            return content;
        } catch(Exception e) {
            throw new RuntimeException(e);
        }
    }
}
