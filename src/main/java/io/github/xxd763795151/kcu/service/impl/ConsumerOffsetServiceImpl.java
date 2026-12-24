package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.vo.GroupOffsetResult;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ConsumerOffsetService;
import io.github.xxd763795151.kcu.utils.GroupOffsets;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.GroupSubscribedToTopicException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.springframework.stereotype.Service;

import java.util.*;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

@Service
public class ConsumerOffsetServiceImpl extends KafkaConsole implements ConsumerOffsetService {
    public ConsumerOffsetServiceImpl(KafkaConfig config) {
        super(config);
    }

    @Override
    public List<GroupOffsetResult> deleteOffsets(Deletion request) {
        if (request == null || request.groupId() == null || request.groupId().isBlank()
                || !("Classic".equals(request.type()) || "Consumer".equals(request.type()))) {
            throw new IllegalArgumentException("请选择 Classic 或 Consumer 消费组");
        }
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        if (connection == null || !connection.toString().equals(request.connectionId())) {
            throw new IllegalArgumentException("当前集群连接已变化，请重新打开消费详情");
        }
        var id = request.groupId();
        if (!id.equals(request.confirmation())) {
            throw new IllegalArgumentException("确认文字与组 ID 不匹配");
        }
        var expected = GroupOffsets.parseOffsets(request.partitions());
        return withAdminClient(admin -> {
            var group = await(admin.describeConsumerGroups(List.of(id), withTimeoutMs(new DescribeConsumerGroupsOptions()))
                    .describedGroups().get(id));
            if (group.type() != GroupType.parse(request.type())) {
                throw new IllegalArgumentException("消费组类型已变化，请刷新组列表");
            }
            var spec = new ListConsumerGroupOffsetsSpec().topicPartitions(expected.keySet());
            var current = await(admin.listConsumerGroupOffsets(Map.of(id, spec),
                    withTimeoutMs(new ListConsumerGroupOffsetsOptions()).requireStable(true))
                    .partitionsToOffsetAndMetadata(id));
            var targets = new LinkedHashSet<TopicPartition>();
            expected.forEach((tp, offset) -> {
                var committed = current.get(tp);
                if (committed != null && committed.offset() == offset) {
                    targets.add(tp);
                }
            });

            // Kafka 在执行时按 Topic 检查订阅，活跃组仍可删除其他 Topic 的位点。
            var result = targets.isEmpty() ? null : admin.deleteConsumerGroupOffsets(id, targets,
                    withTimeoutMs(new DeleteConsumerGroupOffsetsOptions()));
            var rows = new ArrayList<GroupOffsetResult>();
            expected.forEach((tp, offset) -> {
                String error;
                if (!targets.contains(tp)) {
                    error = current.get(tp) == null ? "未读到已提交位点，已跳过" : "位点已变化，已跳过";
                } else {
                    error = deletionError(result, tp);
                }
                rows.add(new GroupOffsetResult(tp.topic(), tp.partition(), offset.toString(), error == null, error));
            });
            return rows;
        });
    }

    private String deletionError(DeleteConsumerGroupOffsetsResult result, TopicPartition tp) {
        try {
            await(result.partitionResult(tp));
            return null;
        } catch (GroupSubscribedToTopicException ex) {
            return "消费组仍在订阅此 Topic，请先停止订阅";
        } catch (GroupAuthorizationException ex) {
            return "Kafka 拒绝授权，删除位点需要该消费组的 DELETE 权限";
        } catch (TopicAuthorizationException ex) {
            return "Kafka 拒绝授权，删除位点需要该 Topic 的 READ 权限";
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return GroupOffsets.failure(ex);
        }
    }
}
