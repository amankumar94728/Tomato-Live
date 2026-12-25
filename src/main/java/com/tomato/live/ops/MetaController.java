package com.tomato.live.ops;

import com.tomato.live.common.TomatoProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Test hooks")
public class MetaController {
    public record Meta(boolean evalEnabled, boolean mockPaymentsEnabled, boolean demoDataEnabled, boolean aiEnabled, long offerTtlSeconds) {}
    private final TomatoProperties props;

    public MetaController(TomatoProperties props) { this.props = props; }

    @GetMapping("/api/meta")
    @SecurityRequirements
    @Operation(summary = "Which optional features this deployment has switched on")
    public Meta meta() {
        return new Meta(props.evalEnabled(), props.mockPaymentsEnabled(), props.demoDataEnabled(), props.ai().apiKey() != null && !props.ai().apiKey().isBlank(),
                props.dispatch().offerTtl().toSeconds());
    }
}
