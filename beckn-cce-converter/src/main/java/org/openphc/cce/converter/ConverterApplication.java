package org.openphc.cce.converter;

import java.util.Arrays;
import org.openphc.cce.converter.deadletter.ReplayDeadLettersCommand;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * beckn-cce-converter: ONIX's audit records in over OTLP, one CloudEvent per referral hand-off out to
 * cce-edge (docs/beckn-cce-converter.md, D-5, D-11).
 *
 * <p>With {@code replay-dead-letters} as its first argument, the jar runs that command instead and
 * exits (CR-15).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ConverterApplication {

    public static void main(String[] args) {
        if (args.length > 0 && ReplayDeadLettersCommand.NAME.equals(args[0])) {
            System.exit(ReplayDeadLettersCommand.run(System.out, Arrays.copyOfRange(args, 1, args.length)));
        }
        SpringApplication.run(ConverterApplication.class, args);
    }
}
