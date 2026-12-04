package com.ghost.publishing.domain;

import java.time.LocalDateTime;

public record AppUser(long id, String role, String roleName, String name, String surname, String middleName,
                      String phone, String email, boolean active, LocalDateTime createdAt) {
    public String fullName() {
        return (surname + " " + name + (middleName == null || middleName.isBlank() ? "" : " " + middleName)).trim();
    }
}
