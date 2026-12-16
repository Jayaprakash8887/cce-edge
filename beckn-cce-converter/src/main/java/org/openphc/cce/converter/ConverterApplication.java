package org.openphc.cce.converter;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * beckn-cce-converter: ONIX's audit records in over OTLP, one CloudEvent per referral hand-off out to
 * cce-edge (docs/beckn-cce-converter.md, D-5, D-11).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ConverterApplication {

    public static void main(String[] args) {
        SpringApplication.run(ConverterApplication.class, args);
    }
}
