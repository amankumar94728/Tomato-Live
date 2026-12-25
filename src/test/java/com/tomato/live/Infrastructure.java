package com.tomato.live;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.LinkedHashMap;
import java.util.Map;
import redis.embedded.RedisServer;

/** Real Postgres and Redis processes on random ports, shared by the tests and by {@link LocalApp}. */
final class Infrastructure {
    static final String WEBHOOK_SECRET = "whsec_aiopen_r2_test";

    private Infrastructure() {}

    static Map<String, String> start() {
        try {
            EmbeddedPostgres postgres = EmbeddedPostgres.builder().setServerConfig("max_connections", "100").start();
            int redisPort;
            try (ServerSocket socket = new ServerSocket(0)) {
                redisPort = socket.getLocalPort();
            }
            RedisServer redis = RedisServer.newRedisServer().port(redisPort).setting("save \"\"").setting("bind 127.0.0.1").build();
            redis.start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    redis.stop();
                    postgres.close();
                } catch (IOException ignored) {
                    // shutting down anyway
                }
            }));
            Map<String, String> p = new LinkedHashMap<>();
            p.put("spring.datasource.url", postgres.getJdbcUrl("postgres", "postgres"));
            p.put("spring.datasource.username", "postgres");
            p.put("spring.datasource.password", "postgres");
            p.put("spring.data.redis.url", "redis://127.0.0.1:" + redisPort);
            p.put("tomato.jwt-secret", "local-only-secret-local-only-secret-0123");
            p.put("tomato.webhook-secret", WEBHOOK_SECRET);
            p.put("tomato.admin-email", "admin@tomato.local");
            p.put("tomato.admin-password", "admin-password");
            p.put("tomato.eval-enabled", "true");
            p.put("tomato.mock-payments-enabled", "true");
            p.put("tomato.demo-data-enabled", "true");
            return p;
        } catch (IOException e) {
            throw new IllegalStateException("Could not start embedded Postgres/Redis", e);
        }
    }
}
