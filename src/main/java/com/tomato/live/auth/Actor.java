package com.tomato.live.auth;

import com.tomato.live.common.ApiException;
import java.util.UUID;

/** Who is calling. Controllers receive it as a parameter. */
public record Actor(UUID id, Role role) {
    public static final Actor SYSTEM = new Actor(null, Role.SYSTEM);

    public boolean isAdmin() { return role == Role.ADMIN; }

    public void require(Role needed) {
        if (role != needed) throw ApiException.forbidden("Only a " + needed.name().toLowerCase() + " can do this");
    }

    public void requireSelfOrAdmin(Role needed, UUID subject) {
        if (isAdmin()) return;
        requireSelf(needed, subject);
    }

    public void requireSelf(Role needed, UUID subject) {
        require(needed);
        if (!id.equals(subject)) throw ApiException.forbidden("This resource belongs to someone else");
    }
}
