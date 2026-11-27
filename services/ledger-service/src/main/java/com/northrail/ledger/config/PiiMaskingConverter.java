package com.northrail.ledger.config;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;

import java.util.regex.Pattern;

public class PiiMaskingConverter extends CompositeConverter<ILoggingEvent> {

    private static final Pattern ACCOUNT_PATTERN = Pattern.compile("\\bCA-(\\d{2})\\d+\\b");
    private static final Pattern BEARER_PATTERN = Pattern.compile("Bearer\\s+[A-Za-z0-9\\-._~+/]+=*");

    @Override
    protected String transform(ILoggingEvent event, String in) {
        String masked = ACCOUNT_PATTERN.matcher(in).replaceAll("CA-$1****");
        return BEARER_PATTERN.matcher(masked).replaceAll("Bearer [REDACTED]");
    }
}