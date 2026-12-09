package jp.hanaawase.web.config;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import jp.hanaawase.web.application.UpdateCoordinator;
import jp.hanaawase.web.application.RoundDraftService;
import jp.hanaawase.persistence.GameService;
import jp.hanaawase.scoring.CardMaster;
import jp.hanaawase.scoring.RoundCalculator;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.core.env.Environment;
import jp.hanaawase.web.lifecycle.ApplicationLifecycle;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

@Configuration(proxyBeanMethods = false)
public class WebConfig {
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(ApplicationLifecycle.class)
    ApplicationLifecycle applicationLifecycle(Environment environment) {
        return new ApplicationLifecycle(Path.of(System.getProperty("user.home")), environment.getProperty("hanaawase.database-path"),
                environment.getProperty("hanaawase.create-database", Boolean.class, false), null);
    }

    @Bean
    ApplicationListener<ApplicationReadyEvent> databaseStartup(ApplicationLifecycle lifecycle) {
        return event -> lifecycle.startInBackground();
    }

    @Bean ReadinessGuard readinessGuard(ApplicationLifecycle lifecycle, UpdateCoordinator coordinator) {
        return new ReadinessGuard(lifecycle, coordinator);
    }

    @Bean
    Clock operationClock() {
        return Clock.systemUTC();
    }

    @Bean
    RoundDraftService roundDraftService(Clock operationClock) {
        return new RoundDraftService(operationClock);
    }

    @Bean
    UpdateCoordinator updateCoordinator(RoundDraftService roundDraftService) {
        return roundDraftService.coordinator();
    }

    /** Caller supplies an already validated master; no startup I/O or default master. */
    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    RoundCalculator roundCalculator(CardMaster master) {
        return new RoundCalculator(master);
    }

    /** Explicit creation only. Lifecycle must validate readiness before production use. */
    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    GameService gameService(Path databasePath) throws SQLException, IOException {
        return new GameService(databasePath);
    }

    /** Reject configuration overrides before any listening socket is opened. */
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> loopbackOnly() {
        return factory -> {
            if (factory.getAddress() == null
                    || !"127.0.0.1".equals(factory.getAddress().getHostAddress())) {
                throw new IllegalStateException("Web server address must be 127.0.0.1");
            }
        };
    }
}
