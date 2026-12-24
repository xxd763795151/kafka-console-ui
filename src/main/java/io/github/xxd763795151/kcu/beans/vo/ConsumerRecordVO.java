package io.github.xxd763795151.kcu.beans.vo;

import io.github.xxd763795151.kcu.beans.MessageSearchLimits;
import lombok.Data;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import java.nio.charset.StandardCharsets;

/**
 * kafka-console-ui.
 *
 * 列表条目仅保留必要元数据与有限长度的 Key 预览，不保留完整 Key、Headers 或 Body。
 *
 * @author xuxd
 * @date 2021-12-11 14:19:35
 **/
@Data
public class ConsumerRecordVO {

    private static final int FIXED_METADATA_BYTES = 64;

    private String topic;

    private int partition;

    private long offset;

    private long timestamp;

    private String keyPreview;

    private boolean keyTruncated;

    private int keySize = -1;

    private int valueSize = -1;

    public static ConsumerRecordVO fromConsumerRecord(ConsumerRecord<?, ?> record) {
        return fromConsumerRecord(record, MessageSearchLimits.KEY_PREVIEW_MAX_BYTES);
    }

    public static ConsumerRecordVO fromConsumerRecord(ConsumerRecord<?, ?> record, int keyPreviewMaxBytes) {
        ConsumerRecordVO vo = new ConsumerRecordVO();
        vo.setTopic(record.topic());
        vo.setPartition(record.partition());
        vo.setOffset(record.offset());
        vo.setTimestamp(record.timestamp());
        vo.setKeySize(record.serializedKeySize());
        vo.setValueSize(record.serializedValueSize());

        byte[] keyBytes = extractKeyBytes(record.key());
        if (keyBytes != null) {
            int limit = Math.max(0, keyPreviewMaxBytes);
            if (keyBytes.length > limit) {
                int cut = utf8SafeCutLength(keyBytes, limit);
                vo.setKeyPreview(new String(keyBytes, 0, cut, StandardCharsets.UTF_8));
                vo.setKeyTruncated(true);
            } else {
                vo.setKeyPreview(new String(keyBytes, StandardCharsets.UTF_8));
                vo.setKeyTruncated(false);
            }
        }
        return vo;
    }

    public long estimatedSummaryBytes() {
        long bytes = FIXED_METADATA_BYTES;
        if (topic != null) {
            bytes += topic.getBytes(StandardCharsets.UTF_8).length;
        }
        if (keyPreview != null) {
            bytes += keyPreview.getBytes(StandardCharsets.UTF_8).length;
        }
        return bytes;
    }

    private static byte[] extractKeyBytes(Object key) {
        if (key == null) {
            return null;
        }
        if (key instanceof byte[] bytes) {
            return bytes;
        }
        return String.valueOf(key).getBytes(StandardCharsets.UTF_8);
    }

    private static int utf8SafeCutLength(byte[] bytes, int maxBytes) {
        if (maxBytes <= 0) {
            return 0;
        }
        if (bytes.length <= maxBytes) {
            return bytes.length;
        }
        // 如果截断位置落在多字节 UTF-8 字符中间，退回到前一个完整字符边界。
        if ((bytes[maxBytes] & 0xC0) != 0x80) {
            return maxBytes;
        }
        int index = maxBytes - 1;
        int steps = 0;
        while (index >= 0 && steps < 4 && (bytes[index] & 0xC0) == 0x80) {
            index--;
            steps++;
        }
        if (index < 0 || steps >= 4) {
            return maxBytes;
        }
        int lead = bytes[index] & 0xFF;
        int charLength;
        if ((lead & 0xE0) == 0xC0) {
            charLength = 2;
        } else if ((lead & 0xF0) == 0xE0) {
            charLength = 3;
        } else if ((lead & 0xF8) == 0xF0) {
            charLength = 4;
        } else {
            return maxBytes;
        }
        return (index + charLength <= maxBytes) ? maxBytes : index;
    }
}
