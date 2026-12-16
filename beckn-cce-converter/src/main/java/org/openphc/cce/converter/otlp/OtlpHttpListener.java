package org.openphc.cce.converter.otlp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.apache.catalina.connector.Connector;
import org.openphc.cce.converter.config.ConverterProperties;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The OTLP/HTTP listener, {@code POST /v1/logs} on {@code converter.otlp.httpPort} (section 8);
 * {@code 0} turns it off. It is a second connector of the web server that serves the actuator on
 * {@code server.port}, and each port serves only its own paths: {@code /v1/logs} is not on
 * {@code server.port}, and the actuator is not on the OTLP port, which ONIX's network reaches (CR-1).
 */
@Configuration(proxyBeanMethods = false)
public class OtlpHttpListener {

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> otlpHttpConnector(ConverterProperties properties) {
        int port = properties.converter().otlp().httpPort();
        return factory -> {
            if (port > 0) {
                Connector connector = new Connector();
                connector.setPort(port);
                factory.addAdditionalConnectors(connector);
            }
        };
    }

    @Bean
    FilterRegistrationBean<PortFilter> otlpPortFilter(ConverterProperties properties) {
        FilterRegistrationBean<PortFilter> registration =
                new FilterRegistrationBean<>(new PortFilter(properties.converter().otlp().httpPort()));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    /** Answers {@code 404} to a request on the wrong port for its path. */
    static class PortFilter extends OncePerRequestFilter {

        private final int otlpPort;

        PortFilter(int otlpPort) {
            this.otlpPort = otlpPort;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            boolean onOtlpPort = otlpPort > 0 && request.getLocalPort() == otlpPort;
            boolean otlpPath = OtlpHttpLogsController.PATH.equals(request.getRequestURI());
            if (onOtlpPort != otlpPath) {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
