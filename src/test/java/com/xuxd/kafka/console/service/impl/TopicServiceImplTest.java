package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.enums.TopicType;
import com.xuxd.kafka.console.beans.vo.TopicDescriptionVO;
import kafka.console.TopicConsole;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.TopicPartitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TopicServiceImplTest {
    @Mock private TopicConsole topics;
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
}
