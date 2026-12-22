package com.tomato.live.support;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.live.auth.Actor;
import com.tomato.live.common.RateLimit;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Support")
public class SupportController {
    public record Question(@JsonAlias({"message", "query", "text", "q"}) @NotBlank @Size(max = 1000) String question,
                           @JsonAlias("orderId") @Size(max = 100) String orderId) {}

    private final SupportService support;

    public SupportController(SupportService support) { this.support = support; }

    @PostMapping("/api/support/ask")
    @RateLimit(name = "support", perMinute = 30)
    @Operation(summary = "Ask about an order",
            description = "Send order_id, or leave it out to ask about your latest order. status, eta_minutes and delay_reason are read from the database.")
    public SupportService.Answer ask(Actor actor, @Valid @RequestBody Question q) { return support.ask(actor, q.question(), q.orderId()); }
}
