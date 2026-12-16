package org.openphc.cce.converter.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import tools.jackson.databind.JsonNode;

/**
 * What the converter posts to the edge: the JSON of the matcher's
 * {@code org.openphc.cce.common.event.CloudEventMessage}, with the same property names (section 5).
 * The converter does not depend on the CCE repositories, so this is its own copy of the properties it
 * sets. Those it leaves unset ({@code sourceeventid}, {@code facilityid}, {@code facilityname},
 * {@code actionid}, {@code protocolinstanceid}, {@code protocoldefinitionid}) are not here at all.
 *
 * @param time RFC 3339, which the matcher reads into an {@code OffsetDateTime}
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonPropertyOrder({"specversion", "id", "source", "type", "subject", "time", "datacontenttype", "correlationid",
        "data"})
public record CloudEventMessage(
        String specversion,
        String id,
        String source,
        String type,
        String subject,
        String time,
        String datacontenttype,
        String correlationid,
        JsonNode data) {
}
