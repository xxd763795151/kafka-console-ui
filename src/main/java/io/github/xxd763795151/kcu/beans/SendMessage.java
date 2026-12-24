package io.github.xxd763795151.kcu.beans;

import java.util.List;
import lombok.Data;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-19 23:28:31
 **/
@Data
public class SendMessage {

    private String topic;

    private int partition;

    private String key;

    private String body;

    private boolean tombstone;

    private int num;

    private long offset;

    private List<Header> headers;

    /**
     * true: sync send.
     */
    private boolean sync;

    @Data
    public static class Header{
        private String headerKey;

        private String headerValue;

        // 编辑已有消息时，保留 Kafka 中实际存在的空名称、空值 Header。
        private boolean preserveEmpty;
    }
}
