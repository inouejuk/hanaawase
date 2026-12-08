package jp.hanaawase.web.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.ui.Model;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;

@Controller
public class StartupController {
    private final ApplicationLifecycle lifecycle;
    public StartupController(ApplicationLifecycle lifecycle) { this.lifecycle = lifecycle; }
    @GetMapping({"/startup", "/startup/status"})
    public String startup(Model model) {
        model.addAttribute("preparationMessage", lifecycle.displayMessage());
        return "startup";
    }

    @GetMapping({"/", "/players", "/players/**", "/games", "/games/**",
            "/drafts", "/drafts/**", "/session/**"})
    public String unavailable() {
        return "redirect:/startup";
    }
}
