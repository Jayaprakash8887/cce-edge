package org.openphc.cce.edge.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Sygnal examples in {@code docs/contracts/examples/} against the pinned Sygnal v0.9 API
 * ({@code docs/contracts/sygnal/sygnal-coordination-apis.yaml}, OpenAPI 3.1, whose schemas are JSON
 * Schema 2020-12): each is a valid request of its action, and the {@code on_flag} example answers the
 * flag example (sygnal-exchange.md section 3.2).
 */
public class SygnalExamplesTest {

    private static final Path CONTRACTS = Path.of("..", "docs", "contracts");
    private static final Path SYGNAL_API = CONTRACTS.resolve("sygnal").resolve("sygnal-coordination-apis.yaml");
    private static final String FLAG = "deviation-flag--accepted-overdue.json";
    private static final String ON_FLAG = "deviation-on-flag--acknowledged.json";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static JsonNode api;

    /** The pinned Sygnal API document, read once. */
    private static synchronized JsonNode api() {
        if (api == null) {
            try (Reader in = Files.newBufferedReader(SYGNAL_API)) {
                Map<String, Object> document = new Yaml().load(in);
                api = JSON.valueToTree(document);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return api;
    }

    @ParameterizedTest
    @ValueSource(strings = {FLAG, ON_FLAG})
    void isAValidRequestOfItsAction(String name) throws IOException {
        JsonNode example = example(name);

        assertThat(requestSchema(example.path("context").path("action").asString()).validate(example))
                .as(name).isEmpty();
    }

    /** A request without a field its action requires is refused: the check has teeth. */
    @Test
    void refusesARequestWithoutARequiredField() throws IOException {
        ObjectNode flag = (ObjectNode) example(FLAG);
        ((ObjectNode) flag.get("context")).remove("messageId");

        assertThat(requestSchema("sygnal/deviation/flag").validate(flag)).isNotEmpty();
    }

    /** The answer echoes the flag's messageId, transactionId and networkId, with the parties swapped. */
    @Test
    void theOnFlagExampleAnswersTheFlagExample() throws IOException {
        JsonNode flag = example(FLAG).path("context");
        JsonNode answer = example(ON_FLAG).path("context");

        for (String field : new String[] {"messageId", "transactionId", "networkId"}) {
            assertThat(answer.path(field)).as(field).isEqualTo(flag.path(field));
        }
        assertThat(answer.path("senderId")).isEqualTo(flag.path("receiverId"));
        assertThat(answer.path("receiverId")).isEqualTo(flag.path("senderId"));
    }

    /**
     * The JSON request body schema of an action, with the API's components for its references. Also
     * used by the edge's tests of the flags it builds.
     */
    public static Schema requestSchema(String action) {
        JsonNode schema = api().path("paths").path("/" + action).path("post").path("requestBody")
                .path("content").path("application/json").path("schema");
        assertThat(schema.isObject()).as("request schema of " + action).isTrue();
        ObjectNode document = ((ObjectNode) schema).deepCopy();
        document.set("components", api().get("components"));
        return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(document);
    }

    private static JsonNode example(String name) throws IOException {
        return JSON.readTree(Files.readString(CONTRACTS.resolve("examples").resolve(name)));
    }
}
