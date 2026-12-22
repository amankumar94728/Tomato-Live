package com.tomato.live.auth;

import com.tomato.live.common.ApiException;
import com.tomato.live.common.TomatoProperties;
import java.util.Locale;
import java.util.UUID;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {
    private record Credentials(UUID id, String role, String passwordHash) {}

    private final JdbcClient db;
    private final PasswordEncoder passwords;
    private final TomatoProperties props;
    private final String decoyHash;

    public AccountService(JdbcClient db, PasswordEncoder passwords, TomatoProperties props) {
        this.db = db;
        this.passwords = passwords;
        this.props = props;
        this.decoyHash = passwords.encode("decoy-password");
    }

    @Transactional
    public UUID register(AuthController.RegisterRequest r) {
        UUID id = UUID.randomUUID();
        try {
            db.sql("insert into users (id, role, name, email, password_hash, lat, lng) values (?,?,?,?,?,?,?)")
                    .params(id, r.role().name(), r.name(), normal(r.email()), passwords.encode(r.password()), r.lat(), r.lng()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("EMAIL_TAKEN", "An account with this email already exists");
        }
        if (r.role() == Role.RIDER) {
            db.sql("insert into riders (id, capacity) values (?,?)").params(id, r.capacity() == null ? 2 : r.capacity()).update();
        } else if (r.role() == Role.RESTAURANT) {
            db.sql("insert into restaurants (id, name, lat, lng, prep_minutes) values (?,?,?,?,?)")
                    .params(id, r.name(), r.lat(), r.lng(), r.prepMinutes() == null ? 15 : r.prepMinutes()).update();
        }
        return id;
    }

    public Actor authenticate(String email, String password) {
        var found = db.sql("select id, role, password_hash from users where email = ?").param(normal(email))
                .query(Credentials.class).optional();
        // Always run one hash comparison so response time does not reveal which emails exist.
        boolean ok = passwords.matches(password, found.map(Credentials::passwordHash).orElse(decoyHash));
        if (!ok || found.isEmpty()) throw ApiException.unauthorized("BAD_CREDENTIALS", "Email or password is wrong");
        return new Actor(found.get().id(), Role.valueOf(found.get().role()));
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedAdmin() {
        if (props.adminEmail() == null || props.adminEmail().isBlank() || props.adminPassword() == null || props.adminPassword().isBlank()) return;
        db.sql("""
                insert into users (id, role, name, email, password_hash) values (?, 'ADMIN', 'Admin', ?, ?)
                on conflict (email) do update set password_hash = excluded.password_hash where users.role = 'ADMIN'""")
                .params(UUID.randomUUID(), normal(props.adminEmail()), passwords.encode(props.adminPassword())).update();
    }

    private static String normal(String email) { return email.trim().toLowerCase(Locale.ROOT); }
}
