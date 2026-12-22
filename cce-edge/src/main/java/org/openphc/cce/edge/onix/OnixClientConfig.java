package org.openphc.cce.edge.onix;

import java.net.http.HttpClient;
import java.time.Duration;

import org.openphc.cce.edge.config.EdgeProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTP client to the Sygnal caller module of the installation's ONIX: the {@code onixRestClient}
 * part of {@code cce-beckn-service}'s {@code ClientsConfig} (C-15).
 *
 * <p>The JDK HTTP client is used, not {@code HttpURLConnection}: it never repeats a POST by itself.
 * A repeated POST would send a flag twice without the sender knowing.
 *
 * <p>It writes and reads JSON with the application's own {@link JsonMapper}. A client made with
 * {@code RestClient.builder()} would otherwise get a plain Jackson 3 mapper, without the
 * application's settings (for example, it would write {@code null} fields).
 *
 * <p>One time limit, {@code cce.edge.onix.callTimeout}, bounds both the connection and the wait for
 * ONIX's answer. ONIX answers a flag once the receiver has answered it.
 */
@Configuration
public class OnixClientConfig {

    public static final String ONIX_CLIENT = "onixRestClient";

    @Bean(ONIX_CLIENT)
    public RestClient onixRestClient(EdgeProperties props, JsonMapper jsonMapper) {
        return build(props.onixCallerUrl(), props.onix().callTimeout(), jsonMapper);
    }

    static RestClient build(String baseUrl, Duration timeout, JsonMapper jsonMapper) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        return RestClient.builder()
                .baseUrl(withoutTrailingSlash(baseUrl))
                .requestFactory(factory)
                .configureMessageConverters(converters -> converters.registerDefaults()
                        .withJsonConverter(new JacksonJsonHttpMessageConverter(jsonMapper)))
                .build();
    }

    /** Every path that is added starts with a slash. A base address that ends in one would give "//". */
    static String withoutTrailingSlash(String url) {
        String u = url == null ? "" : url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }
}
