package com.ainexus.redmine.mcp;

import java.net.URI;

/** Validated Redmine connection settings. */
public record RedmineConfig(String baseUrl, String apiKey, boolean writeEnabled) {

    static final String DEFAULT_URL = "http://localhost:3000";

    /** Validates the values from application.properties (which default to the REDMINE_* env vars). */
    public static RedmineConfig of(String urlValue, String apiKeyValue, boolean writeEnabled) {
        String url = blankToNull(urlValue);
        if (url == null) {
            url = DEFAULT_URL;
        }
        String apiKey = blankToNull(apiKeyValue);
        if (apiKey == null) {
            throw new IllegalStateException(
                    "Redmine API key is required: set redmine.api-key in application.properties or the REDMINE_API_KEY environment variable");
        }

        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("REDMINE_URL is not a valid URL: " + url);
        }
        String scheme = uri.getScheme();
        if (uri.getHost() == null || scheme == null
                || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalStateException("REDMINE_URL must be an http(s) URL with a host, got: " + url);
        }
        return new RedmineConfig(url.replaceAll("/+$", ""), apiKey, writeEnabled);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
