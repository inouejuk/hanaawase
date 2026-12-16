package jp.hanaawase.web.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import jp.hanaawase.web.lifecycle.ReadinessGuard;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {
    @Bean
    SecurityFilterChain webSecurity(HttpSecurity http, ReadinessGuard readiness) throws Exception {
        return http
                .authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
                .csrf(Customizer.withDefaults())
                .requestCache(cache -> cache.disable())
                .formLogin(login -> login.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .exceptionHandling(errors -> errors.accessDeniedHandler(
                        (request, response, failure) -> response.sendError(403)))
                .addFilterBefore(new LocalRequestFilter(), CsrfFilter.class)
                .addFilterAfter(new UnavailableUpdateFilter(readiness), CsrfFilter.class)
                .build();
    }

    /** No CORS exceptions, forwarded-host trust, or LAN host aliases. */
    private static final class LocalRequestFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws ServletException, IOException {
            String authority = "127.0.0.1:" + request.getLocalPort();
            String host = request.getHeader("Host");
            String origin = request.getHeader("Origin");
            boolean validHost = authority.equals(host)
                    || (request.getLocalPort() == 80 && "127.0.0.1".equals(host));
            if (!validHost) {
                response.sendError(400);
            } else if (origin != null && !("http://" + host).equals(origin)) {
                response.sendError(403);
            } else {
                chain.doFilter(request, response);
            }
        }
    }

    /** CSRF precedes readiness. Business updates remain unavailable until their own implementation. */
    private static final class UnavailableUpdateFilter extends OncePerRequestFilter {
        private final ReadinessGuard readiness;
        UnavailableUpdateFilter(ReadinessGuard readiness) { this.readiness = readiness; }
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                FilterChain chain) throws ServletException, IOException {
            if (!CsrfFilter.DEFAULT_CSRF_MATCHER.matches(request)) {
                chain.doFilter(request, response);
            } else {
                // Check the same formal gate used by business reads and Java preparation callbacks.
                if (!readiness.isReady()) { response.sendError(503); return; }
                String path = request.getRequestURI();
                if (request.getMethod().equals("POST") && (path.equals("/session/start") || path.equals("/session/end")
                        || path.equals("/session/setup") || path.equals("/players") || path.equals("/games")
                        || path.matches("/operations/[0-9a-f-]{36}/cancel-unaccepted")
                        || path.matches("/games/[1-9][0-9]*/(resume|drafts)")
                        || path.matches("/games/[1-9][0-9]*/rounds/([1-9]|1[0-2])/(edit|delete)")
                        || path.matches("/drafts/[0-9a-f-]{36}/(selection|confirm-c|participants|cancel-edit|commit|substitute)")
                        || path.matches("/players/[0-9]+/(rename|deactivate)"))) {
                    chain.doFilter(request, response);
                } else {
                    response.sendError(503);
                }
            }
        }
    }
}
