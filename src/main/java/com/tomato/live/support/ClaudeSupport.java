package com.tomato.live.support;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.helpers.BetaRunnableTool;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaToolResultBlockParam;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.ToolRunnerCreateParams;
import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonTypeName;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.TomatoProperties;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Lets Claude choose the tools and phrase the answer. Returns empty on any failure so the caller can fall back. */
@Component
class ClaudeSupport {
    private static final Logger log = LoggerFactory.getLogger(ClaudeSupport.class);

    private static final String SYSTEM = """
            You are the support assistant of Tomato, a food delivery service. You answer questions about the user's orders.

            Facts about an order come only from the tools. Look the order up before you answer, and report its status, ETA and \
            delay reason as the tools return them. If a tool finds no such order, say you could not find it on their account. \
            If no order id is given, list the user's orders and use the most recent unfinished one, or the latest if all are finished.

            Status meanings: PLACED waits for payment or for the restaurant to accept; ACCEPTED means the kitchen is preparing it; \
            READY means the food is cooked and a rider is being assigned or is heading to the restaurant; PICKED_UP means the rider \
            is on the way to the customer; DELIVERED and CANCELLED are final.

            Reply in one to three short, friendly sentences of plain text. Describe the status in everyday words. You cannot change \
            orders or issue refunds, so do not promise either. If the question is not about their orders, say what you can help with.""";

    @JsonTypeName("list_my_orders")
    @JsonClassDescription("List the user's most recent orders with id, status and time placed, newest first. Use when no order id is known.")
    static class ListMyOrders {
        @JsonPropertyDescription("How many orders to return, 1 to 5")
        public int limit;
    }

    @JsonTypeName("get_order_status")
    @JsonClassDescription("Get the current status, payment status, rider and ETA in minutes of one order. Use for 'where is my order'.")
    static class GetOrderStatus {
        @JsonPropertyDescription("The order id, a UUID")
        public String orderId;
    }

    @JsonTypeName("get_delay_reason")
    @JsonClassDescription("Find out whether one order is late, by how long, and which stage caused it. Use for 'why is it late'.")
    static class GetDelayReason {
        @JsonPropertyDescription("The order id, a UUID")
        public String orderId;
    }

    private final AnthropicClient client;
    private final String model;
    private final ObjectMapper mapper;

    ClaudeSupport(TomatoProperties props, ObjectMapper mapper) {
        this.mapper = mapper;
        this.model = props.ai().model();
        var ai = props.ai();
        if (ai.apiKey() == null || ai.apiKey().isBlank()) {
            this.client = null;
            return;
        }
        var builder = AnthropicOkHttpClient.builder().apiKey(ai.apiKey()).timeout(ai.timeout()).maxRetries(1);
        if (ai.baseUrl() != null && !ai.baseUrl().isBlank()) builder.baseUrl(ai.baseUrl());
        this.client = builder.build();
    }

    boolean enabled() { return client != null; }

    Optional<String> answer(String question, String orderId, SupportTools tools) {
        try {
            var params = MessageCreateParams.builder()
                    .model(model)
                    .maxTokens(4000L)
                    .system(SYSTEM)
                    .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                    // If a safety classifier declines, the API retries on a suitable model by itself.
                    .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                    .fallbacksDefault()
                    .addTool(BetaRunnableTool.of(ListMyOrders.class, in -> json(tools.listOrders(in.limit))))
                    .addTool(BetaRunnableTool.of(GetOrderStatus.class, in -> json(tools.orderStatus(in.orderId))))
                    .addTool(BetaRunnableTool.of(GetDelayReason.class, in -> json(tools.delayReason(in.orderId))))
                    .addUserMessage((orderId == null ? "" : "Order id: " + orderId + "\n") + "Question: " + question)
                    .build();
            BetaMessage last = null;
            for (BetaMessage message : client.beta().messages().toolRunner(
                    ToolRunnerCreateParams.builder().initialMessageParams(params).maxIterations(5).build())) {
                last = message;
            }
            if (last == null || !last.stopReason().equals(Optional.of(BetaStopReason.END_TURN))) return Optional.empty();
            String text = last.content().stream().flatMap(b -> b.text().stream()).map(t -> t.text()).collect(Collectors.joining()).trim();
            return text.isEmpty() ? Optional.empty() : Optional.of(text);
        } catch (RuntimeException e) { // API errors, timeouts, malformed tool input: the customer still gets an answer
            log.warn("Claude unavailable, answering from rules: {}", e.getMessage());
            return Optional.empty();
        }
    }

    private BetaToolResultBlockParam.Content json(Object value) {
        try {
            return BetaToolResultBlockParam.Content.ofString(mapper.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
