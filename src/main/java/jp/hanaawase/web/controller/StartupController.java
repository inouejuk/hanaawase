package jp.hanaawase.web.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class StartupController {
    @GetMapping({"/startup", "/startup/status"})
    public String startup() {
        // Display foundation only: no lifecycle, DB inspection, or READY determination yet.
        return "startup";
    }

    @GetMapping({"/", "/players", "/players/**", "/games", "/games/**",
            "/drafts", "/drafts/**", "/session/**"})
    public String unavailable() {
        return "redirect:/startup";
    }
}
