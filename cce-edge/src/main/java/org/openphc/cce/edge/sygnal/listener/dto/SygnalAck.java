package org.openphc.cce.edge.sygnal.listener.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * The Sygnal listener's answer: Sygnal's {@code Ack} body, or its {@code Nack} body when {@code error}
 * is set (sygnal-exchange.md section 3).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class SygnalAck {

    private Message message;

    public static SygnalAck ack(String messageId) {
        return new SygnalAck(Message.builder().status(Status.ACK).messageId(messageId).build());
    }

    public static SygnalAck nack(String messageId, String code, String reason) {
        return new SygnalAck(Message.builder().status(Status.NACK).messageId(messageId)
                .error(new ErrorDetail(code, reason)).build());
    }

    public enum Status { ACK, NACK }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Message {

        private Status status;
        /** The request's {@code context.messageId}; left out when it had none. */
        private String messageId;
        /** Set on a NACK only. */
        private ErrorDetail error;
    }

    /** Sygnal's {@code Error}: named so as not to hide {@code java.lang.Error}. */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ErrorDetail {

        private String code;
        private String message;
    }
}
