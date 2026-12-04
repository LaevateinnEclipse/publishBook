package com.ghost.publishing.security;

import com.ghost.publishing.util.Web;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * В начале каждой транзакции передаёт в БД «кто/откуда» (set_config ... is_local=true),
 * чтобы триггеры аудита записали пользователя, IP и User-Agent вместе с до/после.
 */
@Aspect
@Component
@Order(200)
public class AuditContextAspect {
    private final JdbcClient db;

    public AuditContextAspect(JdbcClient db) {
        this.db = db;
    }

    @Before("@annotation(org.springframework.transaction.annotation.Transactional)")
    public void bindContext() {
        String uid = "", ip = "", ua = "";
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.getPrincipal() instanceof GhostUser u) uid = String.valueOf(u.getId());
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes sra) {
            ip = Web.ip(sra.getRequest());
            String u = Web.ua(sra.getRequest());
            ua = u == null ? "" : u;
        }
        db.sql("""
                select set_config('app.user_id', cast(:u as text), true),
                       set_config('app.ip',      cast(:i as text), true),
                       set_config('app.ua',      cast(:a as text), true)
                """).param("u", uid).param("i", ip).param("a", ua).query().listOfRows();
    }
}
