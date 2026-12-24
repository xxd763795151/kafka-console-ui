package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.impl.ShareGroupServiceImpl;
import io.github.xxd763795151.kcu.utils.GroupOffsets;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.GroupNotEmptyException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ShareGroupServiceTest {
    private final Admin admin = mock(Admin.class);
    private final ShareGroupService service = new ShareGroupServiceImpl(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) { return operation.apply(admin); }
    };

    @BeforeEach void selectCluster() { ContextConfigHolder.CONTEXT_CONFIG.set(new ContextConfig()); }
    @AfterEach void clearCluster() { ContextConfigHolder.CONTEXT_CONFIG.remove(); }

    private void groupState(GroupState state) {
        var groups = mock(DescribeShareGroupsResult.class);
        when(admin.describeShareGroups(eq(List.of("g")), any())).thenReturn(groups);
        var group = mock(ShareGroupDescription.class);
        when(group.groupState()).thenReturn(state);
        when(groups.describedGroups()).thenReturn(Map.of("g", KafkaFuture.completedFuture(group)));
    }

    @Test void validatesAllTargetsBeforeWriting() {
        var p = new GroupOffsetInput("t", 0, "9223372036854775807");
        assertEquals(Long.MAX_VALUE, GroupOffsets.parseOffsets(List.of(p)).get(new TopicPartition("t", 0)));
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(p, p)));
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(p,
                new GroupOffsetInput("t", 1, "9223372036854775808"))));
        verifyNoInteractions(admin);
    }

    @Test void activeGroupCannotReset() {
        groupState(GroupState.STABLE);
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(new GroupOffsetInput("t", 0, "0"))));
        assertThrows(IllegalArgumentException.class, () -> service.initialize("g", List.of(new GroupOffsetInput("t", 0, "0"))));
        verify(admin, never()).alterShareGroupOffsets(anyString(), anyMap(), any());
    }

    @Test void dlqChecksFinalizedLevelBeforeReadingSettingOrRemovingOverride() {
        var result = mock(DescribeFeaturesResult.class);
        var metadata = mock(FeatureMetadata.class);
        when(admin.describeFeatures(any())).thenReturn(result);
        when(result.featureMetadata()).thenReturn(KafkaFuture.completedFuture(metadata));
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.of(7L));
        when(metadata.finalizedFeatures()).thenReturn(Map.of("share.version", new FinalizedVersionRange((short) 1, (short) 1)));
        when(metadata.supportedFeatures()).thenReturn(Map.of("share.version", new SupportedVersionRange((short) 0, (short) 2)));
        String name = "errors.deadletterqueue.topic.name";
        assertThrows(IllegalArgumentException.class, () -> service.dlqSettings("g"));
        assertThrows(IllegalArgumentException.class, () -> service.changeSetting("g", name, "dlq.t", AlterConfigOp.OpType.SET));
        assertThrows(IllegalArgumentException.class, () -> service.changeSetting("g", name, null, AlterConfigOp.OpType.DELETE));
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> service.dlqSettings("g"));
        verify(admin, never()).incrementalAlterConfigs(anyMap(), any());
        verify(admin, never()).describeConfigs(anyCollection(), any());
    }

    @Test void csvSupportsKafkaSingleAndMultiGroupExports() {
        var expected = List.of(new GroupOffsetInput("topic", 0, "9223372036854775807"));
        assertEquals(expected, service.offsetsFromCsv("g", "\uFEFFtopic,0,9223372036854775807\r\n"));
        assertEquals(expected, service.offsetsFromCsv("g,1", "\"g,1\",topic,0,9223372036854775807\ng,topic,0,2\n"));
        verifyNoInteractions(admin);
    }

    @Test void csvRejectsInvalidOrAmbiguousPlans() {
        for (String csv : List.of("t,0,1\nt,0,2", "t,0,1\ng,t,1,2", "g2,t,0,1", "t,2147483648,1",
                "t,0,9223372036854775808", "\"unterminated,t,0,1", "topic,partition,offset")) {
            assertThrows(IllegalArgumentException.class, () -> service.offsetsFromCsv("g", csv), csv);
        }
        verifyNoInteractions(admin);
    }

    @Test void previewsOnlyCommittedPartitionsWithoutLosingPrecision() {
        var description = mock(DescribeConsumerGroupsResult.class);
        when(admin.describeConsumerGroups(eq(List.of("source")), any())).thenReturn(description);
        when(description.describedGroups()).thenReturn(Map.of("source", KafkaFuture.completedFuture(mock(ConsumerGroupDescription.class))));
        var result = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenReturn(result);
        var offsets = new java.util.HashMap<TopicPartition, OffsetAndMetadata>();
        offsets.put(new TopicPartition("t", 1), null);
        offsets.put(new TopicPartition("t", 0), new OffsetAndMetadata(Long.MAX_VALUE));
        when(result.partitionsToOffsetAndMetadata("source")).thenReturn(KafkaFuture.completedFuture(offsets));
        assertEquals(List.of(new GroupOffsetInput("t", 0, Long.toString(Long.MAX_VALUE))), service.committedOffsets("source"));
        offsets.clear();
        assertThrows(IllegalArgumentException.class, () -> service.committedOffsets("source"));
        verify(admin, never()).alterShareGroupOffsets(anyString(), anyMap(), any());
    }

    @Test void onlyInitializationCanCreateMissingGroupAndAuthorizationErrorsStopWriting() {
        var groups = mock(DescribeShareGroupsResult.class);
        when(admin.describeShareGroups(eq(List.of("g")), any())).thenReturn(groups);
        var missing = new KafkaFutureImpl<ShareGroupDescription>();
        missing.completeExceptionally(new GroupIdNotFoundException("g"));
        when(groups.describedGroups()).thenReturn(Map.of("g", missing));
        var targets = List.of(new GroupOffsetInput("t", 0, "7"));
        assertThrows(GroupIdNotFoundException.class, () -> service.reset("g", targets));
        var tp = new TopicPartition("t", 0);
        var result = mock(AlterShareGroupOffsetsResult.class);
        when(admin.alterShareGroupOffsets(eq("g"), eq(Map.of(tp, 7L)), any())).thenReturn(result);
        when(result.partitionResult(tp)).thenReturn(KafkaFuture.completedFuture(null));
        assertTrue(service.initialize("g", targets).get(0).success());
        var denied = new KafkaFutureImpl<ShareGroupDescription>();
        denied.completeExceptionally(new GroupAuthorizationException("denied"));
        when(groups.describedGroups()).thenReturn(Map.of("g", denied));
        assertThrows(GroupAuthorizationException.class, () -> service.initialize("g", targets));
        verify(admin, times(1)).alterShareGroupOffsets(anyString(), anyMap(), any());
    }

    @Test void keepsSuccessfulPartitionsWhenAnotherPartitionFails() {
        groupState(GroupState.EMPTY);
        var result = mock(AlterShareGroupOffsetsResult.class);
        when(admin.alterShareGroupOffsets(eq("g"), anyMap(), any())).thenReturn(result);
        when(result.partitionResult(new TopicPartition("t", 0))).thenReturn(KafkaFuture.completedFuture(null));
        var failure = new KafkaFutureImpl<Void>();
        failure.completeExceptionally(new UnknownTopicOrPartitionException());
        when(result.partitionResult(new TopicPartition("t", 1))).thenReturn(failure);
        var rows = service.reset("g", List.of(new GroupOffsetInput("t", 0, "1"),
                new GroupOffsetInput("t", 1, "2")));
        assertTrue(rows.get(0).success());
        assertFalse(rows.get(1).success());
        assertEquals("Topic 或分区不存在", rows.get(1).error());
    }

    @Test void rejectsEmptyOrMalformedTopicSelectionBeforeWriting() {
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of()));
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of("a", " ")));
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of("a", "a")));
        verifyNoInteractions(admin);
    }

    @Test void activeGroupRejectsBothDeletes() {
        groupState(GroupState.STABLE);
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of("a")));
        assertThrows(IllegalArgumentException.class, () -> service.deleteGroup("g"));
        verify(admin, never()).deleteShareGroupOffsets(anyString(), anySet(), any());
        verify(admin, never()).deleteShareGroups(anyCollection(), any());
    }

    @Test void reportsEveryRequestedTopicOnPartialDeletion() {
        groupState(GroupState.EMPTY);
        var result = mock(DeleteShareGroupOffsetsResult.class);
        when(admin.deleteShareGroupOffsets(eq("g"), eq(Set.of("missing", "a")), any())).thenReturn(result);
        var missing = new KafkaFutureImpl<Void>();
        missing.completeExceptionally(new UnknownTopicOrPartitionException());
        when(result.topicResult("missing")).thenReturn(missing);
        when(result.topicResult("a")).thenReturn(KafkaFuture.completedFuture(null));
        assertEquals(List.of(new ShareGroupService.TopicResult("missing", false, "Topic 不存在或该组没有可删除的位点"),
                new ShareGroupService.TopicResult("a", true, null)), service.deleteOffsets("g", List.of("missing", "a")));
    }

    @Test void propagatesBrokerRefusalIfMemberJoinsAfterEmptyCheck() {
        groupState(GroupState.EMPTY);
        var result = mock(DeleteShareGroupsResult.class);
        when(admin.deleteShareGroups(eq(List.of("g")), any())).thenReturn(result);
        var rejected = new KafkaFutureImpl<Void>();
        rejected.completeExceptionally(new GroupNotEmptyException("group has members"));
        when(result.deletedGroups()).thenReturn(Map.of("g", rejected));
        assertThrows(GroupNotEmptyException.class, () -> service.deleteGroup("g"));
    }
}
