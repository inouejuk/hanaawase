package jp.hanaawase.web.config;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebConfigTest {
    @Test
    void rejectsNonLoopbackAndMissingAddressBeforeBinding() throws Exception {
        var customizer = new WebConfig().loopbackOnly();
        for (String address : new String[]{"0.0.0.0", "192.168.1.2", "::1"}) {
            var factory = new TomcatServletWebServerFactory();
            factory.setAddress(InetAddress.getByName(address));
            assertThatThrownBy(() -> customizer.customize(factory))
                    .isInstanceOf(IllegalStateException.class).hasMessage("Web server address must be 127.0.0.1");
        }
        assertThatThrownBy(() -> customizer.customize(new TomcatServletWebServerFactory()))
                .isInstanceOf(IllegalStateException.class);
        var local = new TomcatServletWebServerFactory();
        local.setAddress(InetAddress.getByName("127.0.0.1"));
        assertThatCode(() -> customizer.customize(local)).doesNotThrowAnyException();
    }
}
