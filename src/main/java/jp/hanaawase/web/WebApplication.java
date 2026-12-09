package jp.hanaawase.web;

import jp.hanaawase.web.lifecycle.RecoveryCommand;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Web entry point. Phase1's jp.hanaawase.Main remains the CLI entry point. */
@SpringBootApplication(exclude = org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration.class)
public class WebApplication {
    public static void main(String[] args) {
        if (RecoveryCommand.requested(args)) {
            System.exit(RecoveryCommand.run(args, System.out, System.err));
            return;
        }
        SpringApplication.run(WebApplication.class, args);
    }
}
