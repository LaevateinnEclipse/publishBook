package com.ghost.publishing.security;

import com.ghost.publishing.crypto.CryptoService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class GhostUserDetailsService implements UserDetailsService {
    private final JdbcClient db;
    private final CryptoService crypto;

    public GhostUserDetailsService(JdbcClient db, CryptoService crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    @Override
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        // почта в БД зашифрована — ищем по слепому индексу (HMAC)
        return db.sql("""
                select u.user_id, u.name, u.surname, u.email, u.password_hash, u.is_active, r.code
                  from users u join roles r on r.role_id = u.role_id where u.email_hash = :h
                """).param("h", crypto.blindIndex(username))
                .query((rs, i) -> new GhostUser(rs.getLong("user_id"), rs.getString("code"),
                        crypto.decrypt(rs.getString("surname")) + " " + crypto.decrypt(rs.getString("name")),
                        crypto.decrypt(rs.getString("email")), rs.getString("password_hash"), rs.getBoolean("is_active")))
                .optional().orElseThrow(() -> new UsernameNotFoundException("Пользователь не найден"));
    }
}
