package org.openphc.cce.edge.converter.delivery;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openphc.cce.common.event.CloudEventMessage;
import org.openphc.cce.edge.converter.delivery.CloudEventValidator.InvalidEventException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The checks of cce-edge-service.md section 7, each named by its field, on the contract example. */
class CloudEventValidatorTest {

    private static final Path EXAMPLE = Path.of("../docs/contracts/examples/handoff-cloudevent--on_status-accepted.json");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CloudEventValidator validator = new CloudEventValidator();

    @Test
    void passesTheContractExample() throws Exception {
        assertThatCode(() -> validator.validate(example())).doesNotThrowAnyException();
    }

    static Stream<Arguments> invalidEvents() {
        return Stream.of(
                invalid("specversion", e -> e.setSpecversion("0.3")),
                invalid("id", e -> e.setId(null)),
                invalid("source", e -> e.setSource(" ")),
                invalid("subject", e -> e.setSubject(null)),
                invalid("time", e -> e.setTime(null)),
                invalid("data", e -> e.setData(null)),
                invalid("data", e -> e.setData(JSON.getNodeFactory().stringNode("a string"))),
                invalid("data.schema", e -> ((ObjectNode) e.getData()).remove("schema")),
                invalid("data.schema", e -> ((ObjectNode) e.getData()).put("schema", "cce-edge/handoff-event/2")));
    }

    private static Arguments invalid(String field, Consumer<CloudEventMessage> change) {
        return Arguments.of(field, change);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidEvents")
    void refusesAnInvalidEventNamingTheField(String field, Consumer<CloudEventMessage> change) throws Exception {
        CloudEventMessage event = example();
        change.accept(event);

        assertThatThrownBy(() -> validator.validate(event))
                .isInstanceOfSatisfying(InvalidEventException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.getField()).isEqualTo(field));
    }

    private static CloudEventMessage example() throws Exception {
        return JSON.readValue(Files.readString(EXAMPLE), CloudEventMessage.class);
    }
}
