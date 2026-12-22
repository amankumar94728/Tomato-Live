package com.tomato.live.support;

import com.tomato.live.auth.Actor;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderService;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.tracking.TrackingService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Answers order questions. Claude phrases the answer when an API key is configured; otherwise, or if
 * Claude fails or contradicts the data, a template does. Both read the same tools, and the status and
 * ETA fields of the reply always come from the database, never from generated text.
 */
@Service
public class SupportService {
    public record Answer(String answer, UUID orderId, OrderStatus status, Integer etaMinutes, Boolean late,
                         DelayAnalyzer.Reason delayReason, List<String> toolCalls, String answeredBy) {}

    private static final Pattern UUID_IN_TEXT = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final Pattern ABOUT_DELAY = Pattern.compile("\\b(late|delay\\w*|slow|long|why|stuck|still)\\b", Pattern.CASE_INSENSITIVE);
    private static final String NO_ORDER = "I couldn't find that order on your account. Please check the order number.";

    private final OrderService service;
    private final OrderRepository orders;
    private final TrackingService tracking;
    private final DelayAnalyzer delays;
    private final ClaudeSupport claude;

    public SupportService(OrderService service, OrderRepository orders, TrackingService tracking, DelayAnalyzer delays, ClaudeSupport claude) {
        this.service = service;
        this.orders = orders;
        this.tracking = tracking;
        this.delays = delays;
        this.claude = claude;
    }

    public Answer ask(Actor actor, String question, String orderId) {
        String target = orderId;
        if (target == null || target.isBlank()) {
            Matcher m = UUID_IN_TEXT.matcher(question);
            target = m.find() ? m.group() : null;
        }
        if (claude.enabled()) {
            SupportTools tools = tools(actor);
            Optional<String> text = claude.answer(question, target, tools);
            if (text.isPresent() && GroundingCheck.passes(text.get(), tools)) return reply(text.get(), tools, "claude");
        }
        SupportTools tools = tools(actor);
        return reply(fromRules(question, target, tools), tools, "rules");
    }

    private SupportTools tools(Actor actor) { return new SupportTools(actor, service, orders, tracking, delays); }

    private static Answer reply(String text, SupportTools t, String by) {
        var f = t.facts;
        return new Answer(text, f == null ? null : f.orderId(), f == null ? null : f.status(), f == null ? null : f.etaMinutes(),
                f == null ? null : f.late(), t.diagnosis == null ? null : t.diagnosis.reason(), List.copyOf(t.calls), by);
    }

    private static String fromRules(String question, String orderId, SupportTools tools) {
        if (orderId == null) {
            var mine = tools.listOrders(5);
            if (mine.isEmpty()) return "You don't have any orders yet.";
            orderId = mine.stream().filter(o -> !o.status().isFinal()).findFirst().orElse(mine.get(0)).orderId().toString();
        }
        boolean aboutDelay = ABOUT_DELAY.matcher(question).find();
        if (aboutDelay) tools.delayReason(orderId);
        else tools.orderStatus(orderId);
        if (tools.facts == null) return NO_ORDER;

        String where = describe(tools.facts);
        if (!aboutDelay || tools.facts.status() == OrderStatus.CANCELLED || tools.facts.paymentStatus() != PaymentStatus.PAID) return where;
        var d = tools.diagnosis;
        if (!d.late()) {
            return where + (tools.facts.status() == OrderStatus.DELIVERED ? " It arrived within the promised time." : " It is currently on schedule.");
        }
        long minutes = Math.max(1, Math.round(d.lateBySeconds() / 60.0));
        return where + " It is about " + minutes + (minutes == 1 ? " minute" : " minutes") + " behind the promised time. " + d.reason().explanation + ".";
    }

    private static String describe(SupportTools.OrderFacts f) {
        String eta = f.etaMinutes() == null ? "" : f.etaMinutes() <= 1 ? " It should arrive in about a minute." : " It should arrive in about " + f.etaMinutes() + " minutes.";
        String rider = f.riderName() == null ? "Your rider" : f.riderName();
        return switch (f.status()) {
            case PLACED -> switch (f.paymentStatus()) {
                case PENDING -> "Your order is placed, but we have not received the payment yet. The restaurant can accept it once payment succeeds.";
                case FAILED -> "Your order is placed, but the payment failed. Please pay again so the restaurant can accept it.";
                default -> "Your order is placed and paid. We are waiting for the restaurant to accept it." + eta;
            };
            case ACCEPTED -> "The restaurant has accepted your order and is preparing it." + eta;
            case READY -> f.riderAssigned() ? "Your food is ready and " + rider + " is on the way to the restaurant to collect it." + eta
                    : "Your food is ready and we are assigning a rider." + eta;
            case PICKED_UP -> rider + " has picked up your order and is on the way to you." + eta;
            case DELIVERED -> "Your order has been delivered.";
            case CANCELLED -> "Your order was cancelled." + (f.paymentStatus() == PaymentStatus.REFUND_PENDING ? " Your refund is being processed." : "");
        };
    }
}
