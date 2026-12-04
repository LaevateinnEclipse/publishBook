package com.ghost.publishing.security;

import com.ghost.publishing.crypto.CryptoService;
import com.ghost.publishing.domain.Role;
import com.ghost.publishing.service.EventService;
import com.ghost.publishing.util.Web;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Вход/выход, отказ в доступе: корректный ответ об ошибке + запись в аудит (требование §9 ТЗ). */
@Component
public class AuthHandlers implements AuthenticationSuccessHandler, AuthenticationFailureHandler,
        AccessDeniedHandler, AuthenticationEntryPoint {

    private final EventService events;
    private final CryptoService crypto;

    public AuthHandlers(EventService events, CryptoService crypto) {
        this.events = events;
        this.crypto = crypto;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest req, HttpServletResponse res, Authentication auth) throws IOException {
        GhostUser u = (GhostUser) auth.getPrincipal();
        events.audit(u.getId(), "LOGIN", "session", u.getId(), null, Web.ip(req), Web.ua(req));
        res.sendRedirect(req.getContextPath() + Role.of(u.getRole()).home);
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest req, HttpServletResponse res, AuthenticationException ex) throws IOException {
        String typed = req.getParameter("username");
        String actor = typed == null || typed.isBlank() ? "—" : "вход#" + crypto.blindIndex(typed).substring(0, 8);
        events.log("WARN", "auth", "Неудачная попытка входа (" + ex.getClass().getSimpleName() + ")", actor, Web.ip(req));
        res.sendRedirect(req.getContextPath() + "/login?error");
    }

    @Override
    public void handle(HttpServletRequest req, HttpServletResponse res, AccessDeniedException ex) throws IOException {
        Long uid = null;
        String actor = "anonymous";
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.getPrincipal() instanceof GhostUser u) {
            uid = u.getId();
            actor = "user#" + u.getId();
        }
        String what = req.getMethod() + " " + req.getRequestURI();
        events.audit(uid, "ACCESS_DENIED", "http", null, what, Web.ip(req), Web.ua(req));
        events.log("WARN", "access", "Отказ в доступе: " + what, actor, Web.ip(req));
        if (req.getRequestURI().startsWith("/api/")) {
            json(res, 403, "forbidden", "Недостаточно прав для этой операции");
        } else {
            res.sendError(403);
        }
    }

    @Override
    public void commence(HttpServletRequest req, HttpServletResponse res, AuthenticationException ex) throws IOException {
        if (req.getRequestURI().startsWith("/api/")) {
            json(res, 401, "unauthorized", "Требуется вход в систему");
        } else {
            res.sendRedirect(req.getContextPath() + "/login");
        }
    }

    private static void json(HttpServletResponse res, int status, String code, String msg) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter().write("{\"error\":\"" + code + "\",\"message\":\"" + msg + "\"}");
    }
}
