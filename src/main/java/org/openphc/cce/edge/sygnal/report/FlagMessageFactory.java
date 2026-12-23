package org.openphc.cce.edge.sygnal.report;

import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.openphc.cce.edge.config.EdgeProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The {@code sygnal/deviation/flag} message of sygnal-exchange.md section 2.4: a report in its
 * envelope. Each queued flag gets a new {@code messageId}, which the outbox keeps across retries. The
 * outbox sender sets {@code receiverUri} from the receiver's record in the network's registry
 * (section 5).
 */
@Component
public class FlagMessageFactory {

    public static final String ACTION = "sygnal/deviation/flag";
    static final String VERSION = "2.0.0";

    private final JsonMapper mapper;
    private final String networkId;
    private final Clock clock;

    @Autowired
    public FlagMessageFactory(JsonMapper mapper, EdgeProperties props) {
        this(mapper, props.network().id(), Clock.systemUTC());
    }

    FlagMessageFactory(JsonMapper mapper, String networkId, Clock clock) {
        this.mapper = mapper;
        this.networkId = networkId;
        this.clock = clock;
    }

    /** The report, sent by the served participant to the receiver, timestamped now. */
    public ObjectNode flag(JsonNode report, String senderId, String receiverId, String transactionId) {
        ObjectNode context = mapper.createObjectNode();
        context.put("version", VERSION);
        context.put("action", ACTION);
        context.put("networkId", networkId);
        context.put("senderId", senderId);
        context.put("receiverId", receiverId);
        context.put("transactionId", transactionId);
        context.put("messageId", UUID.randomUUID().toString());
        context.put("timestamp", DateTimeFormatter.ISO_INSTANT.format(clock.instant().truncatedTo(ChronoUnit.MILLIS)));
        ObjectNode flag = mapper.createObjectNode();
        flag.set("context", context);
        flag.set("message", report.deepCopy());
        return flag;
    }
}
