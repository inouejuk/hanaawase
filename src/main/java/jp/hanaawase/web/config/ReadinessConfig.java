package jp.hanaawase.web.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jp.hanaawase.web.lifecycle.ReadinessGuard;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** All business GETs pass this gate, including form/display preparation and direct URLs. */
@Configuration(proxyBeanMethods = false)
public class ReadinessConfig implements WebMvcConfigurer {
    private final ReadinessGuard guard;
    public ReadinessConfig(ReadinessGuard guard) { this.guard = guard; }
    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
                if (guard.isReady()) return true;
                if (request.getMethod().equals("GET") || request.getMethod().equals("HEAD")) response.sendRedirect("/startup");
                else response.sendError(503);
                return false;
            }
        }).addPathPatterns("/", "/players", "/players/**", "/games", "/games/**", "/drafts", "/drafts/**", "/session", "/session/**");
    }
}
