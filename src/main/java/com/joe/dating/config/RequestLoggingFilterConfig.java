package com.joe.dating.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.CommonsRequestLoggingFilter;

@Configuration
public class RequestLoggingFilterConfig {

    @Bean
    public CommonsRequestLoggingFilter logFilter() {
        CommonsRequestLoggingFilter filter
                = new CommonsRequestLoggingFilter();
        filter.setIncludeQueryString(false); // query strings can carry tokens
        filter.setIncludePayload(false); // payloads contain plaintext passwords
        filter.setMaxPayloadLength(10000);
        filter.setIncludeHeaders(false); // headers contain JWTs
        filter.setAfterMessagePrefix("REQUEST DATA : ");
        return filter;
    }
}