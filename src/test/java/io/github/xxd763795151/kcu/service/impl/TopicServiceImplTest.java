package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.enums.TopicType;
import io.github.xxd763795151.kcu.beans.vo.TopicDescriptionVO;
import io.github.xxd763795151.kcu.beans.vo.TopicPartitionVO;
import io.github.xxd763795151.kcu.client.MessageConsole;
import io.github.xxd763795151.kcu.client.TopicConsole;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TopicServiceImplTest {
    @Mock private TopicConsole topics;
    @Mock private MessageConsole messages;
    @Mock private ConsumerRecord<byte[], byte[]> first;
    @InjectMocks private TopicServiceImpl service;

    @Test void getTopicNameList() {
        var names = Set.of("orders", "__consumer_offsets");
        when(topics.getTopicNameList(true)).thenReturn(names);
        assertEquals(names, service.getTopicNameList(true).getData());
    }

    @Test void getTopicList() {
        var orders = new TopicDescription("orders", false, List.of(mock(TopicPartitionInfo.class)));
        var offsets = new TopicDescription("__consumer_offsets", true, List.of());
        var names = Set.of(orders.name(), offsets.name());
        when(topics.getTopicNameList(true)).thenReturn(names);
        when(topics.getTopicList(names)).thenReturn(new ArrayList<>(List.of(orders, offsets)));

        Stream<?> data = assertInstanceOf(Stream.class, service.getTopicList(null, TopicType.ALL).getData());
        var rows = data.map(TopicDescriptionVO.class::cast).toList();
        assertEquals(List.of("__consumer_offsets", "orders"), rows.stream().map(TopicDescriptionVO::getName).toList());
        assertTrue(rows.get(0).isInternal());
        assertEquals(1, rows.get(1).getPartitions());
    }

    @Test void namedTopicIsFilteredWithoutEnumeratingTheCluster() {
        var internal = new TopicDescription("__consumer_offsets", true, List.of());
        when(topics.getTopicList(Set.of(internal.name()))).thenReturn(List.of(internal));
        var normal = service.getTopicList(internal.name(), TopicType.NORMAL);
        var system = service.getTopicList(internal.name(), TopicType.SYSTEM);
        assertEquals(0, assertInstanceOf(Stream.class, normal.getData()).count());
        assertEquals(1, assertInstanceOf(Stream.class, system.getData()).count());
        verify(topics, never()).getInternalTopicNameList();
        verify(topics, never()).getTopicNameList(anyBoolean());
    }

    @Test void dailyStatsRequireMatchingPartitionSets() {
        var first = new TopicPartition("orders", 0);
        var second = new TopicPartition("orders", 1);
        when(topics.getOffsetForTimestamp(eq("orders"), anyLong()))
                .thenReturn(Map.of(first, 12L), Map.of(first, 5L), Map.of(first, 2L),
                        Map.of(first, 12L, second, 4L), Map.of(first, 5L), Map.of(first, 2L));
        var data = assertInstanceOf(Map.class, service.sendStats("orders").getData());
        assertEquals(Map.of("detail", List.of(Map.of("partition", 0, "num", 7L)), "total", 7L), data.get("today"));
        assertEquals(Map.of("detail", List.of(Map.of("partition", 0, "num", 3L)), "total", 3L), data.get("yesterday"));
        var changed = service.sendStats("orders");
        assertNotEquals(0, changed.getCode());
        assertNull(changed.getData());
    }

    @Test void distinguishesEmptyElrFromUnreportedFields() {
        var leader = new Node(0, "broker", 9092);
        var replicas = List.of(leader);
        var empty = TopicPartitionVO.from(new TopicPartitionInfo(0, leader, replicas, replicas, List.of(), List.of()));
        var unreported = TopicPartitionVO.from(new TopicPartitionInfo(1, leader, replicas, replicas));

        assertEquals(List.of(), empty.getElr());
        assertEquals(List.of(), empty.getLastKnownElr());
        assertNull(unreported.getElr());
        assertNull(unreported.getLastKnownElr());
        assertEquals(List.of("0"), unreported.getIsr());
    }

    @Test void keepsLeaderlessPartitionAndLoadsOffsetsOnlyForOnlinePartitions() {
        var leader = new Node(1, "broker", 9092);
        var offline = new Node(12, "", -1);
        var replicas = List.of(offline, leader);
        var down = new TopicPartitionInfo(0, null, List.of(offline), List.of(), List.of(offline), List.of(offline));
        var up = new TopicPartitionInfo(1, leader, replicas, List.of(leader), List.of(offline), List.of());
        var tp = new TopicPartition("orders", 1);
        when(topics.getTopicList(Set.of("orders"))).thenReturn(List.of(new TopicDescription("orders", false, List.of(down, up))));
        when(topics.getTopicOffset("orders", List.of(tp))).thenReturn(new TopicConsole.PartitionOffsets(Map.of(tp, 0L), Map.of(tp, 3L)));
        when(first.timestamp()).thenReturn(123L);
        when(messages.searchBy(Map.of(tp, 0L))).thenReturn(Map.of(tp, first));
        when(messages.searchBy(Map.of(tp, 2L))).thenReturn(Map.of());

        var rows = assertInstanceOf(List.class, service.getTopicPartitionInfo("orders").getData());
        var unavailable = assertInstanceOf(TopicPartitionVO.class, rows.get(0));
        assertNull(unavailable.getLeader());
        assertEquals(List.of("12"), unavailable.getLastKnownElr());
        assertNull(unavailable.getBeginOffset());
        assertNull(unavailable.getEndOffset());
        assertNull(unavailable.getDiff());
        assertEquals(-1L, unavailable.getBeginTime());

        var available = assertInstanceOf(TopicPartitionVO.class, rows.get(1));
        assertEquals(leader.toString(), available.getLeader());
        assertEquals(List.of("Broker 12", "broker:9092 (id: 1)"), available.getReplicas());
        assertEquals(List.of("1"), available.getIsr());
        assertEquals(List.of("12"), available.getElr());
        assertEquals(List.of(), available.getLastKnownElr());
        assertEquals(0L, available.getBeginOffset());
        assertEquals(3L, available.getEndOffset());
        assertEquals(3L, available.getDiff());
        assertEquals(123L, available.getBeginTime());
        assertEquals(-1L, available.getEndTime());
    }

    @Test void skipsAllOffsetAndMessageLookupsWhenNoLeaderIsAvailable() {
        var offline = new Node(7, "", -1);
        var info = new TopicPartitionInfo(0, null, List.of(offline), List.of(), List.of(), List.of(offline));
        when(topics.getTopicList(Set.of("orders"))).thenReturn(List.of(new TopicDescription("orders", false, List.of(info))));

        var rows = assertInstanceOf(List.class, service.getTopicPartitionInfo("orders").getData());
        var row = assertInstanceOf(TopicPartitionVO.class, rows.get(0));
        assertEquals(List.of(), row.getElr());
        assertEquals(List.of("7"), row.getLastKnownElr());
        verify(topics, never()).getTopicOffset(anyString(), anyList());
        verifyNoInteractions(messages);
    }

    @Test void missingOffsetsDoNotHideElrOrImplyAnEmptyPartition() {
        var leader = new Node(1, "broker", 9092);
        var other = new Node(0, "other", 9092);
        var info = new TopicPartitionInfo(0, leader, List.of(leader, other), List.of(leader), List.of(other), List.of());
        var empty = new TopicPartitionInfo(1, leader, List.of(leader), List.of(leader), List.of(), List.of());
        var tp = new TopicPartition("orders", 0);
        var emptyTp = new TopicPartition("orders", 1);
        when(topics.getTopicList(Set.of("orders"))).thenReturn(List.of(new TopicDescription("orders", false, List.of(info, empty))));
        when(topics.getTopicOffset("orders", List.of(tp, emptyTp)))
            .thenReturn(new TopicConsole.PartitionOffsets(Map.of(emptyTp, 0L), Map.of(emptyTp, 0L)));

        var rows = assertInstanceOf(List.class, service.getTopicPartitionInfo("orders").getData());
        var row = assertInstanceOf(TopicPartitionVO.class, rows.get(0));
        assertEquals(List.of("0"), row.getElr());
        assertNull(row.getDiff());
        assertEquals(-1L, row.getEndTime());
        assertEquals(0L, assertInstanceOf(TopicPartitionVO.class, rows.get(1)).getDiff());
        verifyNoInteractions(messages);
    }
}
