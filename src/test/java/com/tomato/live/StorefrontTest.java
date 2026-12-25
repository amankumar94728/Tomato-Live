package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;

/** The endpoints the website needs on top of the required contract. */
class StorefrontTest extends ApiTest {
    private List<String> listed() {
        return StreamSupport.stream(get("/api/restaurants", null).body().spliterator(), false).map(r -> r.path("id").asText()).toList();
    }

    private Party register(String role) {
        var r = post("/api/auth/register", null, Map.of("role", role, "name", "Corner Cafe", "email", UUID.randomUUID() + "@test.example",
                "password", "long-enough-1", "lat", 40.0, "lng", 10.0));
        assertThat(r.status()).isEqualTo(201);
        return new Party(r.body().path("id").asText(), r.body().path("token").asText());
    }

    private Res delete(String path, String token) { return send(request(path, token).method("DELETE", HttpRequest.BodyPublishers.noBody()).build()); }

    @Test
    void aRestaurantIsListedWhileItHasAMenu() {
        Party cafe = register("RESTAURANT"), other = register("RESTAURANT");
        assertThat(listed()).doesNotContain(cafe.id());
        String item = post("/api/restaurants/menu", cafe.token(), Map.of("name", "Toast", "price", 50)).body().path("id").asText();
        assertThat(listed()).contains(cafe.id());
        assertThat(delete("/api/restaurants/menu/" + item, other.token()).status()).isEqualTo(404);
        assertThat(delete("/api/restaurants/menu/" + item, register("CUSTOMER").token()).status()).isEqualTo(403);
        assertThat(delete("/api/restaurants/menu/" + item, null).status()).isEqualTo(401);
        assertThat(delete("/api/restaurants/menu/" + item, cafe.token()).status()).isEqualTo(204);
        assertThat(listed()).doesNotContain(cafe.id());
    }

    @Test
    void testActorsStayOffTheStorefront() { assertThat(listed()).doesNotContain(world(0, 1, 2).restaurant().id()); }

    @Test
    void demoAccountsSignInButNoneIsAdmin() {
        for (String who : List.of("customer", "rider", "dosa-junction")) {
            var session = post("/api/auth/login", null, Map.of("email", who + "@demo.tomato.local", "password", "tomato-demo"));
            assertThat(session.status()).isEqualTo(200);
            assertThat(session.body().path("role").asText()).isNotEqualTo("ADMIN");
            assertThat(get("/api/me", session.body().path("token").asText()).body().path("email").asText()).isEqualTo(who + "@demo.tomato.local");
        }
        assertThat(get("/api/me", null).status()).isEqualTo(401);
    }
}
