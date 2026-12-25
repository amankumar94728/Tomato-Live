package com.tomato.live.auth;

import com.tomato.live.common.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Auth")
public class ProfileController {
    public record Profile(UUID id, String role, String name, String email, Double lat, Double lng) {}

    private final JdbcClient db;

    public ProfileController(JdbcClient db) { this.db = db; }

    @GetMapping("/api/me")
    @Operation(summary = "The signed-in account")
    public Profile me(Actor actor) {
        return db.sql("select id, role, name, email, lat, lng from users where id = ?").param(actor.id())
                .query(Profile.class).optional().orElseThrow(() -> ApiException.notFound("Account"));
    }
}
