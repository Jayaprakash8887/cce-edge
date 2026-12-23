package org.openphc.cce.edge.sygnal.listener;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.apache.catalina.connector.Connector;
import org.openphc.cce.edge.config.EdgeProperties;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The Sygnal listener's own port, {@code cce.edge.sygnal.port} (C-16, N-8). The port is a second
 * Tomcat connector. A filter keeps the two listeners apart, both ways:
 *
 * <ul>
 *   <li>A request on the Sygnal port goes to {@link SygnalListenerController}, whatever its path
 *       (D-20). So that port serves nothing else: not the protocol service's API, not the actuator.
 *   <li>A request for the listener's path on any other port is answered {@code 404}.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class SygnalPortConfig {

    private final Connector connector;

    public SygnalPortConfig(EdgeProperties props) {
        connector = new Connector();
        connector.setPort(props.sygnal().port());
    }

    /** The port the listener is bound to: {@code cce.edge.sygnal.port}, or the one picked for {@code 0}. */
    public int localPort() {
        return connector.getLocalPort();
    }

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> sygnalConnector() {
        return factory -> factory.addAdditionalConnectors(connector);
    }

    @Bean
    FilterRegistrationBean<SygnalPortFilter> sygnalPortFilter() {
        FilterRegistrationBean<SygnalPortFilter> registration = new FilterRegistrationBean<>(new SygnalPortFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    final class SygnalPortFilter extends OncePerRequestFilter {

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (request.getLocalPort() == localPort()) {
                request.getRequestDispatcher(SygnalListenerController.PATH).forward(request, response);
            } else if (request.getRequestURI().startsWith(SygnalListenerController.PATH)) {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
            } else {
                chain.doFilter(request, response);
            }
        }
    }
}
