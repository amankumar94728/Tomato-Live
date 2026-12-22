package com.tomato.live.eval;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.tomato.live.auth.Role;
import com.tomato.live.auth.TokenService;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.TomatoProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Test hook: creates ready-to-use actors with tokens. Answers 404 unless EVAL_ENABLED=true. */
@RestController
@Tag(name = "Test hooks")
public class EvalController {
    public record Near(@NotNull @DecimalMin("-85") @DecimalMax("85") Double lat,
                       @JsonAlias("lon") @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}
    public record Request(@Min(0) @Max(1000) int riders, @Min(0) @Max(1000) int restaurants, @Min(0) @Max(1000) int customers,
                          @Valid Near near, @JsonAlias("riderCapacity") @Min(1) @Max(10) Integer riderCapacity) {}
    public record RiderActor(UUID id, String token, int capacity) {}
    public record RestaurantActor(UUID id, String token, double lat, double lng) {}
    public record CustomerActor(UUID id, String token, double lat, double lng) {}
    public record Actors(List<RiderActor> riders, List<RestaurantActor> restaurants, List<CustomerActor> customers) {}

    private static final Object[][] MENU = {
            {"Margherita Pizza", "299.00"}, {"Paneer Tikka Bowl", "249.00"}, {"Masala Dosa", "120.00"}, {"Veg Biryani", "220.00"}, {"Cold Coffee", "99.00"}};
    private static final String[] RIDERS = {"Asha", "Ravi", "Meena", "Imran", "Kiran", "Divya", "Joseph", "Farah"};
    private static final String[] RESTAURANTS = {"Basil & Clay", "Dosa Junction", "The Paneer Project", "Biryani Bureau"};

    private final TomatoProperties props;
    private final TokenService tokens;
    private final JdbcTemplate jdbc;

    public EvalController(TomatoProperties props, TokenService tokens, JdbcTemplate jdbc) {
        this.props = props;
        this.tokens = tokens;
        this.jdbc = jdbc;
    }

    @PostMapping("/api/eval/actors")
    @SecurityRequirements
    @Transactional
    @Operation(summary = "Create test riders, restaurants and customers",
            description = "Restaurants are placed exactly at `near`. Customers get a saved address 1 to 3 km away. "
                    + "Riders are offline until their first location ping.")
    public Actors create(@Valid @RequestBody Request r) {
        if (!props.evalEnabled()) throw ApiException.notFound("Endpoint");
        Near near = r.near() == null ? new Near(12.9716, 77.5946) : r.near();
        int capacity = r.riderCapacity() == null ? 2 : r.riderCapacity();

        List<RiderActor> riders = new ArrayList<>();
        List<RestaurantActor> restaurants = new ArrayList<>();
        List<CustomerActor> customers = new ArrayList<>();
        List<Object[]> users = new ArrayList<>(), riderRows = new ArrayList<>(), restaurantRows = new ArrayList<>(), menuRows = new ArrayList<>();

        for (int i = 0; i < r.riders(); i++) {
            UUID id = UUID.randomUUID();
            users.add(new Object[] {id, "RIDER", RIDERS[i % RIDERS.length], null, null});
            riderRows.add(new Object[] {id, capacity});
            riders.add(new RiderActor(id, tokens.issue(id, Role.RIDER), capacity));
        }
        for (int i = 0; i < r.restaurants(); i++) {
            UUID id = UUID.randomUUID();
            String name = RESTAURANTS[i % RESTAURANTS.length];
            users.add(new Object[] {id, "RESTAURANT", name, near.lat(), near.lng()});
            restaurantRows.add(new Object[] {id, name, near.lat(), near.lng()});
            for (Object[] item : MENU) menuRows.add(new Object[] {UUID.randomUUID(), id, item[0], new BigDecimal((String) item[1])});
            restaurants.add(new RestaurantActor(id, tokens.issue(id, Role.RESTAURANT), near.lat(), near.lng()));
        }
        for (int i = 0; i < r.customers(); i++) {
            UUID id = UUID.randomUUID();
            double angle = ThreadLocalRandom.current().nextDouble(2 * Math.PI), km = ThreadLocalRandom.current().nextDouble(1, 3);
            double lat = near.lat() + km / 111 * Math.sin(angle);
            double lng = near.lng() + km / 111 * Math.cos(angle) / Math.cos(Math.toRadians(near.lat()));
            users.add(new Object[] {id, "CUSTOMER", "Customer " + (i + 1), lat, lng});
            customers.add(new CustomerActor(id, tokens.issue(id, Role.CUSTOMER), lat, lng));
        }
        jdbc.batchUpdate("insert into users (id, role, name, lat, lng) values (?,?,?,?,?)", users);
        jdbc.batchUpdate("insert into riders (id, capacity) values (?,?)", riderRows);
        jdbc.batchUpdate("insert into restaurants (id, name, lat, lng) values (?,?,?,?)", restaurantRows);
        jdbc.batchUpdate("insert into menu_items (id, restaurant_id, name, price) values (?,?,?,?)", menuRows);
        return new Actors(riders, restaurants, customers);
    }
}
