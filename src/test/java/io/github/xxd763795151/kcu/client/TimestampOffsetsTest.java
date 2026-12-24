package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TimestampOffsetsTest {
    private final Admin admin = mock();
    private final TopicPartition first = new TopicPartition("orders", 0);
    private final TopicPartition second = new TopicPartition("orders", 1);

    @Test
    void fallsBackOnlyForPartitionsWithoutMatchingMessages() throws Exception {
        when(admin.listOffsets(anyMap(), any(ListOffsetsOptions.class))).thenAnswer(call -> {
            var request = call.<Map<TopicPartition, OffsetSpec>>getArgument(0);
            assertEquals(1234, call.<ListOffsetsOptions>getArgument(1).timeoutMs());
            if (request.containsKey(first)) {
                assertEquals(Set.of(first, second), request.keySet());
                request.values().forEach(spec -> assertInstanceOf(OffsetSpec.TimestampSpec.class, spec));
                return new ListOffsetsResult(Map.of(first, offset(0), second, offset(-1)));
            }
            assertEquals(Set.of(second), request.keySet());
            assertInstanceOf(OffsetSpec.LatestSpec.class, request.get(second));
            return new ListOffsetsResult(Map.of(second, offset(17)));
        });
        assertEquals(Map.of(first, new OffsetAndMetadata(0), second, new OffsetAndMetadata(17)),
                TimestampOffsets.resolve(admin, List.of(first, second), 1000, 1234));
        verify(admin, times(2)).listOffsets(anyMap(), any(ListOffsetsOptions.class));
    }

    @Test
    void completeResponseDoesNotRequestEndOffsets() throws Exception {
        when(admin.listOffsets(anyMap(), any(ListOffsetsOptions.class)))
                .thenReturn(new ListOffsetsResult(Map.of(first, offset(5))));
        assertTrue(TimestampOffsets.resolve(admin, List.of(), 1000, 1234).isEmpty());
        assertEquals(5, TimestampOffsets.resolve(admin, List.of(first), 1000, 1234).get(first).offset());
        verify(admin).listOffsets(anyMap(), any(ListOffsetsOptions.class));
    }

    @Test
    void incompleteTimestampOrEndOffsetsNeverTriggerAPartialReset() {
        var console = new ConsumerConsole(new KafkaConfig()) {
            @Override public <T> T withAdminClient(Function<Admin, T> operation) {
                return operation.apply(admin);
            }
        };
        when(admin.listOffsets(anyMap(), any(ListOffsetsOptions.class))).thenReturn(
                new ListOffsetsResult(Map.of(first, offset(2))),
                new ListOffsetsResult(Map.of(first, offset(2), second, offset(-1))),
                new ListOffsetsResult(Map.of()));
        ContextConfigHolder.CONTEXT_CONFIG.set(new ContextConfig());
        try {
            for (int i = 0; i < 2; i++) {
                var result = console.resetOffsetByTimestamp("group", List.of(first, second), 1000L);
                assertFalse(result.success());
                assertTrue(result.message().contains(second.toString()));
            }
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
        verify(admin, times(3)).listOffsets(anyMap(), any(ListOffsetsOptions.class));
        verifyNoMoreInteractions(admin);
    }

    private static KafkaFuture<ListOffsetsResultInfo> offset(long value) {
        return KafkaFuture.completedFuture(new ListOffsetsResultInfo(value, 1000L, Optional.empty()));
    }
}
