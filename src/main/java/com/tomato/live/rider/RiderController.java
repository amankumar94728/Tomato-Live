package com.tomato.live.rider;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.live.auth.Actor;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.RateLimit;
import com.tomato.live.dispatch.OfferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/riders/{id}")
@Tag(name = "Riders")
public class RiderController {
    // GEO sets only cover latitudes up to about 85 degrees.
    public record Ping(
            @JsonAlias("latitude") @NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
            @JsonAlias({"longitude", "lon"}) @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}
    public record Ok(boolean ok) {}
    public record Offers(List<OfferService.OfferView> offers) {}
    public record RiderView(UUID id, String name, boolean online, int capacity, int activeLoad, int pendingOffers,
                            Double lat, Double lng, Instant lastSeenAt) {}
    private record Row(String name, int capacity, int activeLoad, int reserved) {}

    private final RiderLocationStore locations;
    private final OfferService offers;
    private final JdbcClient db;

    public RiderController(RiderLocationStore locations, OfferService offers, JdbcClient db) {
        this.locations = locations;
        this.offers = offers;
        this.db = db;
    }

    @PostMapping("/location")
    @RateLimit(name = "location", perMinute = 600)
    @Operation(summary = "Report my position", description = "Send every 5 seconds. After 60 seconds of silence a rider goes offline and gets no offers.")
    public Ok location(Actor actor, @PathVariable UUID id, @Valid @RequestBody Ping ping) {
        actor.requireSelf(Role.RIDER, id);
        locations.ping(id, ping.lat(), ping.lng());
        return new Ok(true);
    }

    @GetMapping
    @Operation(summary = "Rider state: online, load and last position")
    public RiderView get(Actor actor, @PathVariable UUID id) {
        actor.requireSelfOrAdmin(Role.RIDER, id);
        Row row = db.sql("select u.name, r.capacity, r.active_load, r.reserved from riders r join users u on u.id = r.id where r.id = ?")
                .param(id).query(Row.class).optional().orElseThrow(() -> ApiException.notFound("Rider"));
        var position = locations.last(id).orElse(null);
        return new RiderView(id, row.name(), position != null && position.online(), row.capacity(), row.activeLoad(), row.reserved(),
                position == null ? null : position.lat(), position == null ? null : position.lng(),
                position == null ? null : position.updatedAt());
    }

    @GetMapping("/offers")
    @Operation(summary = "My open offers", description = "Only offers that can still be accepted are listed.")
    public Offers offers(Actor actor, @PathVariable UUID id) {
        actor.requireSelfOrAdmin(Role.RIDER, id);
        return new Offers(offers.open(id));
    }

    @PostMapping("/offers/{offerId}/accept")
    @Operation(summary = "Accept an offer",
            description = "Safe to retry: accepting the same offer twice returns the same result. "
                    + "Returns 409 OFFER_EXPIRED after 30 seconds, and 409 OFFER_CLOSED if it was rejected or cancelled.")
    public OfferService.Accepted accept(Actor actor, @PathVariable UUID id, @PathVariable UUID offerId) {
        actor.requireSelf(Role.RIDER, id);
        return offers.accept(actor, offerId);
    }

    @PostMapping("/offers/{offerId}/reject")
    @Operation(summary = "Decline an offer so the next rider gets it immediately")
    public Ok reject(Actor actor, @PathVariable UUID id, @PathVariable UUID offerId) {
        actor.requireSelf(Role.RIDER, id);
        offers.reject(actor, offerId);
        return new Ok(true);
    }
}
