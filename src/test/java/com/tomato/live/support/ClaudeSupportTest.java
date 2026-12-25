package com.tomato.live.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.tomato.live.common.TomatoProperties;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs the real SDK tool loop against a stand-in for the Claude API. */
class ClaudeSupportTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<JsonNode> requests = new ArrayList<>();
    private final Deque<String> replies = new ArrayDeque<>();
    private HttpServer server;
    private ClaudeSupport claude;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(json.readTree(exchange.getRequestBody()));
            String reply = replies.poll();
            byte[] out = (reply == null ? "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"down\"}}" : reply).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply == null ? 500 : 200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        var ai = new TomatoProperties.Ai("test-key", "claude-opus-5-6", Duration.ofSeconds(5), "http://127.0.0.1:" + server.getAddress().getPort());
        claude = new ClaudeSupport(new TomatoProperties(null, null, null, null, null, null, false, false, false, false, null, ai), json);
    }

    @AfterEach
    void stop() { server.stop(0); }

    private static String message(String stop, String content) {
        return "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-opus-5-6\",\"content\":[" + content
                + "],\"stop_reason\":\"" + stop + "\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}";
    }

    private static SupportTools stubTools() {
        return new SupportTools(null, null, null, null, null) {
            @Override
            Object orderStatus(String orderId) {
                calls.add("get_order_status");
                return new NotFound("No such order for this user: " + orderId);
            }
        };
    }

    @Test
    void runsTheToolClaudeAsksForAndReturnsItsAnswer() {
        replies.add(message("tool_use", "{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"get_order_status\",\"input\":{\"orderId\":\"abc\"}}"));
        replies.add(message("end_turn", "{\"type\":\"text\",\"text\":\"I could not find that order.\",\"citations\":null}"));
        SupportTools tools = stubTools();
        assertThat(claude.answer("Where is it?", "abc", tools)).contains("I could not find that order.");
        assertThat(tools.calls).containsExactly("get_order_status");
        assertThat(requests).hasSize(2);
        assertThat(requests.get(0).path("tools")).extracting(t -> t.path("name").asText())
                .containsExactlyInAnyOrder("list_my_orders", "get_order_status", "get_delay_reason");
        assertThat(requests.get(1).path("messages").toString()).contains("tool_result", "No such order for this user: abc");
    }

    @Test
    void anOutageOrRefusalFallsBackToTheRules() {
        assertThat(claude.answer("Where is it?", null, stubTools())).isEqualTo(Optional.empty());
        replies.add(message("refusal", ""));
        assertThat(claude.answer("Where is it?", null, stubTools())).isEqualTo(Optional.empty());
    }
}
