package jp.hanaawase.web.config;

import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class WebConfig {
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
