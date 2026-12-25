package com.tomato.live.order;

import com.tomato.live.auth.Actor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/restaurants")
@Tag(name = "Restaurants")
public class RestaurantController {
    public record NewItem(@NotBlank @Size(max = 120) String name,
                          @NotNull @DecimalMin("0.01") @Digits(integer = 6, fraction = 2) BigDecimal price) {}
    public record RestaurantView(OrderService.Restaurant restaurant, List<OrderService.MenuItem> menu) {}

    private final OrderService service;

    public RestaurantController(OrderService service) { this.service = service; }

    @GetMapping
    @Operation(summary = "Restaurants that take orders")
    public List<OrderService.Listing> list() { return service.listings(); }

    @GetMapping("/{id}")
    @Operation(summary = "A restaurant and its menu")
    public RestaurantView get(@PathVariable UUID id) { return new RestaurantView(service.restaurant(id), service.menu(id)); }

    @PostMapping("/menu")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add an item to my menu, or change its price (restaurant)")
    public OrderService.MenuItem add(Actor actor, @Valid @RequestBody NewItem item) {
        return service.addMenuItem(actor, item.name(), item.price());
    }

    @DeleteMapping("/menu/{itemId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove an item from my menu (restaurant)")
    public void remove(Actor actor, @PathVariable UUID itemId) { service.removeMenuItem(actor, itemId); }
}
