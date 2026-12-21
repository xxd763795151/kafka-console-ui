package kafka.console;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.requests.ListOffsetsResponse;

/** Topic 统计和按时间重置消费位点共用同一套分区回退规则。 */
final class TimestampOffsets {
    private TimestampOffsets() {}

    static Map<TopicPartition, OffsetAndMetadata> resolve(Admin admin, Collection<TopicPartition> partitions,
                                                          long timestamp, int timeoutMs)
            throws ExecutionException, InterruptedException {
        var request = new HashMap<TopicPartition, OffsetSpec>();
        partitions.forEach(tp -> request.put(tp, OffsetSpec.forTimestamp(timestamp)));
        var offsets = new HashMap<TopicPartition, OffsetAndMetadata>();
        if (request.isEmpty()) {
            return offsets;
        }
        var results = admin.listOffsets(request, new ListOffsetsOptions().timeoutMs(timeoutMs)).all().get();
        var fallback = new HashMap<TopicPartition, OffsetSpec>();
        for (var tp : request.keySet()) {
            var result = results.get(tp);
            if (result == null) {
                throw new IllegalArgumentException("Missing timestamp offset for " + tp);
            }
            if (result.offset() == ListOffsetsResponse.UNKNOWN_OFFSET) {
                fallback.put(tp, OffsetSpec.latest());
            } else {
                offsets.put(tp, new OffsetAndMetadata(result.offset()));
            }
        }
        if (!fallback.isEmpty()) {
            var ends = admin.listOffsets(fallback, new ListOffsetsOptions().timeoutMs(timeoutMs)).all().get();
            for (var tp : fallback.keySet()) {
                var end = ends.get(tp);
                if (end == null) {
                    throw new IllegalArgumentException("Missing end offset for " + tp);
                }
                offsets.put(tp, new OffsetAndMetadata(end.offset()));
            }
        }
        return offsets;
    }
}
