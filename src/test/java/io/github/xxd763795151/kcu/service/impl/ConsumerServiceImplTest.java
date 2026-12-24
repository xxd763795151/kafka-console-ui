package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.CounterList;
import io.github.xxd763795151.kcu.beans.vo.ConsumerGroupVO;
import io.github.xxd763795151.kcu.client.ConsumerConsole;
import org.apache.kafka.clients.admin.ConsumerGroupDescription;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.common.TopicPartition;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ConsumerServiceImplTest {
    @Mock private ConsumerConsole consumers;
    @InjectMocks private ConsumerServiceImpl service;

    @Test void failedReadAfterDeletionIsNotAnEmptyGroup() {
        when(consumers.getConsumerDetail("orders")).thenThrow(GroupAuthorizationException.forGroupId("orders"));
        var result = service.getConsumerDetail("orders");
        assertNotEquals(0, result.getCode());
        assertTrue(result.getMsg().contains("授权"));
        assertNull(result.getData());
    }

    @Test void subscriptionForwardsOnlyTheSelectedProtocol() {
        for (GroupType type : new GroupType[]{null, GroupType.CLASSIC, GroupType.CONSUMER}) {
            when(consumers.addSubscription("orders", "input", type)).thenReturn(KafkaOperationResult.ok());
            var response = service.addSubscription("orders", "input", type == null ? null : type.toString());
            assertEquals(0, response.getCode());
            verify(consumers).addSubscription("orders", "input", type);
        }
    }

    @Test void unsupportedSubscriptionTypeDoesNotAccessKafka() {
        for (var type : Set.of("Streams", "Share", "invalid")) {
            assertNotEquals(0, service.addSubscription("orders", "input", type).getCode());
        }
        verifyNoInteractions(consumers);
    }

    @Test void unknownEndOffsetCannotReduceTheTotalLag() {
        var known = new ConsumerConsole.TopicPartitionConsumeInfo(new TopicPartition("orders", 0),
                "reader", 3, 8L, 5, "", "", "");
        var unknown = new ConsumerConsole.TopicPartitionConsumeInfo(new TopicPartition("orders", 1),
                "reader", 7, null, -1, "", "", "");
        when(consumers.getConsumerDetail("reader")).thenReturn(List.of(unknown, known));
        var topics = assertInstanceOf(Map.class, service.getConsumerDetail("reader").getData());
        var detail = assertInstanceOf(Map.class, topics.get("orders"));
        assertEquals(-1L, detail.get("lag"));
        assertEquals(2, assertInstanceOf(List.class, detail.get("data")).size());
    }

    @Test void emptyStateFilterResultSkipsDescriptions() {
        when(consumers.getConsumerGroupIdList(Set.of(GroupState.EMPTY))).thenReturn(Set.of());
        var data = service.getConsumerGroupList(null, Set.of(GroupState.EMPTY)).getData();
        assertEquals(0, assertInstanceOf(CounterList.class, data).getTotal());
        verify(consumers, never()).getConsumerGroupList(any());
    }

    @Test void getConsumerGroupList() {
        var group = mock(ConsumerGroupDescription.class);
        when(group.groupId()).thenReturn("orders");
        when(group.groupState()).thenReturn(GroupState.EMPTY);
        var ids = Set.of("orders");
        when(consumers.getConsumerGroupIdList(null)).thenReturn(ids);
        when(consumers.getConsumerGroupList(ids)).thenReturn(Set.of(group));

        CounterList<?> result = assertInstanceOf(CounterList.class, service.getConsumerGroupList(null, null).getData());
        assertEquals(1, result.getTotal());
        var row = assertInstanceOf(ConsumerGroupVO.class, result.getList().get(0));
        assertEquals("orders", row.getGroupId());
        assertEquals("EMPTY", row.getState());
    }
}
