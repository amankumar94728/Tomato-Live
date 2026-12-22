package com.tomato.live.support;

import com.tomato.live.order.OrderStatus;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Last line of defence: rejects generated text that states something the tools did not say. */
final class GroundingCheck {
    /** Phrases that claim something has already happened, with the statuses in which that is true. */
    private static final Map<Pattern, Set<OrderStatus>> CLAIMS = Map.of(
            claim("(?:has|have|was|were|is|been|already) (?:been |already |successfully )*(?:delivered|dropped off)"), Set.of(OrderStatus.DELIVERED),
            claim("(?:has|have|was|were|is|been|already) (?:been |already )*cancell?ed"), Set.of(OrderStatus.CANCELLED),
            claim("(?:has|have|was|were|is|been|already) (?:been |already |just )*(?:picked up|collected)|out for delivery"), Set.of(OrderStatus.PICKED_UP, OrderStatus.DELIVERED),
            claim("(?:food|order|it) is (?:now )?ready"), Set.of(OrderStatus.READY, OrderStatus.PICKED_UP, OrderStatus.DELIVERED),
            claim("being prepared|preparing (?:your|the|it)"), Set.of(OrderStatus.ACCEPTED));
    private static final Pattern MINUTES = Pattern.compile("(\\d{1,4})\\s*(?:-\\s*)?min", Pattern.CASE_INSENSITIVE);

    private GroundingCheck() {}

    static boolean passes(String text, SupportTools tools) {
        if (tools.calls.isEmpty()) return false; // answered without looking anything up
        var facts = tools.facts;
        for (var claim : CLAIMS.entrySet()) {
            if (claim.getKey().matcher(text).find() && (facts == null || !claim.getValue().contains(facts.status()))) return false;
        }
        Matcher minutes = MINUTES.matcher(text);
        while (minutes.find()) if (!known(Long.parseLong(minutes.group(1)), tools)) return false;
        return true;
    }

    private static boolean known(long minutes, SupportTools tools) {
        if (tools.facts != null && tools.facts.etaMinutes() != null && Math.abs(tools.facts.etaMinutes() - minutes) <= 1) return true;
        if (tools.diagnosis == null) return false;
        if (Math.abs(tools.diagnosis.lateBySeconds() / 60.0 - minutes) <= 1) return true;
        return tools.diagnosis.stages().stream().anyMatch(s -> close(s.actualSeconds(), minutes) || close(s.budgetSeconds(), minutes) || close(s.overrunSeconds(), minutes));
    }

    private static boolean close(long seconds, long minutes) { return Math.abs(seconds / 60.0 - minutes) <= 1; }

    private static Pattern claim(String regex) { return Pattern.compile("\\b(?:" + regex + ")\\b", Pattern.CASE_INSENSITIVE); }
}
