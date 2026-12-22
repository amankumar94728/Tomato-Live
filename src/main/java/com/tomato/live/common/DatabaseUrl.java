package com.tomato.live.common;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/** Hosts such as Render, Railway and Neon provide postgres://user:pass@host/db; JDBC needs another shape. */
public final class DatabaseUrl {
    private DatabaseUrl() {}

    public static void adaptFromEnvironment() {
        String raw = System.getenv("DATABASE_URL");
        if (raw == null || raw.isBlank()) return;
        if (raw.startsWith("jdbc:")) {
            System.setProperty("spring.datasource.url", raw);
            return;
        }
        URI uri = URI.create(raw);
        String port = uri.getPort() > 0 ? ":" + uri.getPort() : "";
        String query = uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery();
        System.setProperty("spring.datasource.url", "jdbc:postgresql://" + uri.getHost() + port + uri.getPath() + query);
        if (uri.getRawUserInfo() != null) {
            String[] parts = uri.getRawUserInfo().split(":", 2);
            System.setProperty("spring.datasource.username", decode(parts[0]));
            if (parts.length > 1) System.setProperty("spring.datasource.password", decode(parts[1]));
        }
    }

    private static String decode(String value) {
        return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
    }
}
