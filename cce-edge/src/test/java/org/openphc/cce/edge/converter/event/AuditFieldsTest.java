package org.openphc.cce.edge.converter.event;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Section 7: ONIX's audit fields file, docs/contracts/onix/audit-fields.yaml, is in {@code selective}
 * mode and lists, for each hand-off action, exactly the body paths {@link HandoffEventBuilder} reads. A
 * path the builder reads but the file leaves out would always be absent; a path the file lists but the
 * builder does not read is exported for nothing.
 */
class AuditFieldsTest {

    static final Path AUDIT_FIELDS = Path.of("..", "docs", "contracts", "onix", "audit-fields.yaml");

    @Test
    void listsExactlyThePathsTheBuilderReadsForEachHandoffAction() throws IOException {
        Map<String, Object> file = load();
        @SuppressWarnings("unchecked")
        Map<String, List<String>> selected = (Map<String, List<String>>) file.get("selectedFields");

        assertThat(file.get("mode")).isEqualTo("selective");
        assertThat(handoffActions()).isNotEmpty().allSatisfy(action ->
                assertThat(selected.get(action)).as(action)
                        .doesNotHaveDuplicates()
                        .containsExactlyInAnyOrderElementsOf(HandoffEventBuilder.BODY_PATHS));
    }

    @Test
    void exportsOnlyContextIdentifiersForEveryOtherAction() throws IOException {
        @SuppressWarnings("unchecked")
        Map<String, List<String>> selected = (Map<String, List<String>>) load().get("selectedFields");

        assertThat(selected.get("default"))
                .containsExactlyInAnyOrder("context.action", "context.messageId", "context.transactionId");
    }

    private static Map<String, Object> load() throws IOException {
        try (Reader in = Files.newBufferedReader(AUDIT_FIELDS)) {
            return new Yaml().load(in);
        }
    }

    /** The hand-off actions of the hand-off event's schema: the defaults of converter.handoffActions. */
    private static List<String> handoffActions() throws IOException {
        JsonNode schema = JsonMapper.builder().build().readTree(Files.readString(HandoffEventBuilderTest.SCHEMA));
        List<String> actions = new ArrayList<>();
        schema.path("properties").path("action").path("enum").forEach(a -> actions.add(a.asString()));
        return actions;
    }
}
