package com.ghost.publishing.web;

import com.ghost.publishing.domain.Role;
import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.NavService;
import com.ghost.publishing.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** Общие данные для всех страниц: пользователь, навигация по роли, настройки (тема, формат даты). */
@ControllerAdvice
public class GlobalModel {
    private final NavService nav;
    private final UserService users;

    public GlobalModel(NavService nav, UserService users) {
        this.nav = nav;
        this.users = users;
    }

    @ModelAttribute
    public void common(Model m, Authentication auth, HttpServletRequest req) {
        m.addAttribute("uri", req.getRequestURI());
        if (auth != null && auth.getPrincipal() instanceof GhostUser u) {
            m.addAttribute("me", u);
            m.addAttribute("roleTitle", Role.of(u.getRole()).title);
            m.addAttribute("nav", nav.forRole(u.getRole()));
            m.addAttribute("settings", users.settings(u.getId()));
        } else {
            m.addAttribute("settings", UserService.Settings.defaults());
        }
    }
}
