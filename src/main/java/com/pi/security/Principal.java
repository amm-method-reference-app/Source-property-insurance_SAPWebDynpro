package com.pi.security;

import java.util.Set;

/** The authenticated caller resolved from a session token on each service call. Immutable. */
public final class Principal {

    private final long userId;
    private final String username;
    private final String role;
    private final Set<String> permissions;
    private final String correlationId;

    public Principal(long userId, String username, String role, Set<String> permissions, String correlationId) {
        this.userId = userId;
        this.username = username;
        this.role = role;
        this.permissions = permissions;
        this.correlationId = correlationId;
    }

    public long getUserId() {
        return userId;
    }

    public String getUsername() {
        return username;
    }

    public String getRole() {
        return role;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public boolean has(String permission) {
        return permissions.contains(permission);
    }

    public Set<String> getPermissions() {
        return permissions;
    }
}
