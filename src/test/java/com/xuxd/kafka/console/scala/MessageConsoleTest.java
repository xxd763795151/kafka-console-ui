package com.xuxd.kafka.console.scala;

import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import kafka.console.MessageConsole;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import scala.Function1;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MessageConsoleTest {
    private final KafkaConsumer<byte[], byte[]> consumer = mock();
    private final MessageConsole console = new MessageConsole(new KafkaConfig()) {
        @Override public Object withConsumerAndCatchError(Function1<KafkaConsumer<byte[], byte[]>, Object> read,
                                                         Function1<Exception, Object> onError, Properties extra) {
            assertEquals("false", extra.getProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG));
            return read.apply(consumer);
        }
    };

    @BeforeEach void selectCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.set(new ContextConfig());
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void transactionMarkerAtLogEndDoesNotBlockOtherPartitions() {
        var marker = new TopicPartition("orders", 0);
        var data = new TopicPartition("orders", 1);
        var record = new ConsumerRecord<byte[], byte[]>("orders", 1, 0, null, null);
        when(consumer.beginningOffsets(anyCollection())).thenReturn(Map.of(marker, 0L, data, 0L));
        when(consumer.endOffsets(anyCollection())).thenReturn(Map.of(marker, 2L, data, 1L));
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(), Map.of(marker, new OffsetAndMetadata(2))))
                .thenReturn(new ConsumerRecords<>(Map.of(data, List.of(record)), Map.of(data, new OffsetAndMetadata(1))))
                .thenThrow(new AssertionError("Already reached the end of both partitions"));

        assertEquals(Map.of(data, record), console.searchBy(Map.of(marker, 1L, data, 0L)));
    }

    @Test void skippedOffsetDoesNotReturnAnUnrelatedLaterMessage() {
        var tp = new TopicPartition("orders", 0);
        var record = new ConsumerRecord<byte[], byte[]>("orders", 0, 2, null, null);
        when(consumer.beginningOffsets(anyCollection())).thenReturn(Map.of(tp, 0L));
        when(consumer.endOffsets(anyCollection())).thenReturn(Map.of(tp, 3L));
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, List.of(record)), Map.of(tp, new OffsetAndMetadata(3))));

        assertTrue(console.searchBy(Map.of(tp, 1L)).isEmpty());
    }
}
