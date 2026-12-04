package com.ghost.publishing.web;

import com.ghost.publishing.config.GhostProps;
import com.ghost.publishing.domain.Role;
import com.ghost.publishing.security.GhostUser;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class AuthController {
    private final GhostProps props;

    public AuthController(GhostProps props) {
        this.props = props;
    }

    @GetMapping("/login")
    public String login(Authentication auth, Model m) {
        if (auth != null && auth.getPrincipal() instanceof GhostUser u) return "redirect:" + Role.of(u.getRole()).home;
        m.addAttribute("demo", props.demoData());
        m.addAttribute("demoPassword", props.demoPassword());
        return "login";
    }

    @GetMapping("/")
    public String root(@AuthenticationPrincipal GhostUser u) {
        return "redirect:" + Role.of(u.getRole()).home;
    }
}
