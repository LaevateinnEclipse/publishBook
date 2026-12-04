package com.ghost.publishing.web;

import com.ghost.publishing.service.UserService;
import com.ghost.publishing.service.ManuscriptService;
import com.ghost.publishing.util.Web;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class RegistrationController {
    private final UserService users;
    private final ManuscriptService manuscripts;

    public RegistrationController(UserService users, ManuscriptService manuscripts) {
        this.users = users;
        this.manuscripts = manuscripts;
    }

    @GetMapping("/register")
    public String form(Model model) {
        model.addAttribute("genres", manuscripts.genres());
        return "register";
    }

    @PostMapping("/register")
    public String register(@RequestParam String name, @RequestParam String surname,
                           @RequestParam(required = false) String middleName,
                           @RequestParam(required = false) String phone,
                           @RequestParam String email, @RequestParam String password,
                           @RequestParam(defaultValue = "AUTHOR") String role,
                           RedirectAttributes redirect) {
        try {
            if (!"AUTHOR".equals(role) && !"ARTIST".equals(role)) throw new IllegalArgumentException("Выберите, кто вы: автор или художник");
            users.create(role, name, surname, middleName, phone, email, password);
            redirect.addFlashAttribute("ok", "ARTIST".equals(role) ? "Аккаунт художника создан. Теперь войдите в систему." : "Аккаунт автора создан. Теперь войдите в систему.");
            return "redirect:/login";
        } catch (Exception e) {
            redirect.addFlashAttribute("err", Web.err(e));
            return "redirect:/register";
        }
    }
}
