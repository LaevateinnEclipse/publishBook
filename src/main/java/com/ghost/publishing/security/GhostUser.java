package com.ghost.publishing.security;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

import java.util.List;

public class GhostUser extends User {
    private final long id;
    private final String role;
    private final String fullName;

    public GhostUser(long id, String role, String fullName, String email, String passwordHash, boolean active) {
        super(email, passwordHash, active, true, true, true, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        this.id = id;
        this.role = role;
        this.fullName = fullName;
    }

    public long getId() { return id; }
    public String getRole() { return role; }
    public String getFullName() { return fullName; }
}
