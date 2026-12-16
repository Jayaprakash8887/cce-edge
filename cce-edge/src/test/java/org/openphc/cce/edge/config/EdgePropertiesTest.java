package org.openphc.cce.edge.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class EdgePropertiesTest {

    /** An unset CCE_EDGE_INTAKE_API_KEY reaches the binding as the placeholder's text. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "${CCE_EDGE_INTAKE_API_KEY}"})
    void refusesToStartWithoutAnIntakeKey(String apiKey) {
        EdgeProperties properties = new EdgeProperties();
        properties.getIntake().setApiKey(apiKey);

        assertThatThrownBy(properties::check)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CCE_EDGE_INTAKE_API_KEY");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a-key"})
    void startsWithAnIntakeKey(String apiKey) {
        EdgeProperties properties = new EdgeProperties();
        properties.getIntake().setApiKey(apiKey);

        assertThatCode(properties::check).doesNotThrowAnyException();
    }
}
