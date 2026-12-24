package io.github.xxd763795151.kcu.beans.vo;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import org.apache.kafka.common.utils.Bytes;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-12 12:45:23
 **/
@Data
public class MessageDetailVO {

    private String topic;

    private int partition;

    private long offset;

    private long timestamp;

    private String timestampType;

    private List<HeaderVO> headers = new ArrayList<>();

    private Object key;

    private Object value;

    private boolean textEditable;

    // 原字段保留反序列化类型，另给浏览器提供精确的 Long 和 Kafka Bytes 文本。
    public String getKeyText() {
        return displayText(key);
    }

    public String getValueText() {
        return displayText(value);
    }

    private static String displayText(Object field) {
        return field instanceof Long || field instanceof Bytes ? field.toString() : null;
    }

    private List<ConsumerVO> consumers;

    private String consumerWarning;

    @Data
    public static class HeaderVO {
        String key;

        String value;

        String base64;
    }

    @Data
    public static class ConsumerVO {
        String groupId;

        String status;
    }
}
