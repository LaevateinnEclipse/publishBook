package com.ghost.publishing.web;

import com.ghost.publishing.security.GhostUser;
import com.ghost.publishing.service.UserService;
import com.ghost.publishing.util.Web;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Личная информация и пользовательские настройки (доступно любой роли, только своя запись). */
@Controller
@RequestMapping("/profile")
public class ProfileController {
    private final UserService users;

    public ProfileController(UserService users) {
        this.users = users;
    }

    @GetMapping
    public String page(@AuthenticationPrincipal GhostUser me, Model m) {
        m.addAttribute("profile", users.byId(me.getId()).orElseThrow());
        return "profile";
    }

    @PostMapping
    public String update(@AuthenticationPrincipal GhostUser me, @RequestParam String name, @RequestParam String surname,
                         @RequestParam(required = false) String middleName, @RequestParam(required = false) String phone,
                         @RequestParam String email, RedirectAttributes ra) {
        try {
            users.updateProfile(me.getId(), name, surname, middleName, phone, email);
            ra.addFlashAttribute("ok", "Личные данные сохранены. Если вы изменили почту, при следующем входе используйте новую.");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/profile";
    }

    @PostMapping("/password")
    public String password(@AuthenticationPrincipal GhostUser me, @RequestParam String current, @RequestParam String next,
                           RedirectAttributes ra) {
        try {
            users.changePassword(me.getId(), current, next);
            ra.addFlashAttribute("ok", "Пароль изменён");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/profile";
    }

    @PostMapping("/settings")
    public String settings(@AuthenticationPrincipal GhostUser me, @RequestParam String theme, @RequestParam String language,
                           @RequestParam String dateFormat, @RequestParam String currency, @RequestParam int pageSize,
                           RedirectAttributes ra) {
        try {
            users.saveSettings(me.getId(), new UserService.Settings(theme, language, dateFormat, currency, pageSize));
            ra.addFlashAttribute("ok", "Настройки сохранены на сервере и будут действовать на любом устройстве");
        } catch (Exception e) {
            ra.addFlashAttribute("err", Web.err(e));
        }
        return "redirect:/profile";
    }

    /** Быстрое переключение темы кнопкой в шапке (fetch из ghost.js). */
    @PostMapping("/theme")
    @ResponseBody
    public ResponseEntity<Void> theme(@AuthenticationPrincipal GhostUser me, @RequestParam String theme) {
        try {
            users.setTheme(me.getId(), theme);
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }
}
