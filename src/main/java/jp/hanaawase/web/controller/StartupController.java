package jp.hanaawase.web.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.ui.Model;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import jp.hanaawase.web.lifecycle.StartupView;

@Controller
public class StartupController {
    private final ApplicationLifecycle lifecycle;
    private final ReadinessGuard guard;
    public StartupController(ApplicationLifecycle lifecycle, ReadinessGuard guard) { this.lifecycle = lifecycle; this.guard = guard; }
    @GetMapping({"/startup", "/startup/status"})
    public String startup(Model model) {
        model.addAttribute("startup", StartupView.of(lifecycle, guard));
        return "startup";
    }

    @GetMapping({"/", "/players", "/players/**", "/games", "/games/**",
            "/drafts", "/drafts/**", "/session/**"})
    public String unavailable() {
        return "redirect:/startup";
    }
}
