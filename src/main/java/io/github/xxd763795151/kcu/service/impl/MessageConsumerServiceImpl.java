package io.github.xxd763795151.kcu.service.impl;

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.vo.MessageDetailVO;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.service.MessageConsumerService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

import static io.github.xxd763795151.kcu.service.impl.ConsumerBatchQueries.*;
import static java.util.concurrent.TimeUnit.*;

@Service
public class MessageConsumerServiceImpl extends KafkaConsole implements MessageConsumerService {
    private final KafkaConfig config;
    private final ClusterRoleRelationService clusterRoles;
    private final ConsumerQuerySlots slots;
    private final Cache<String, Preview> previews;
    private final Ticker clock;

    private record Scope(ConsumerQueryScope access, TopicPartition partition, long offset) {}

    private record Preview(Scope scope, List<String> groups, long remainingNanos) {}

    @Autowired
    public MessageConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles, ConsumerQuerySlots slots) {
        this(config, clusterRoles, slots, Ticker.systemTicker());
    }

    MessageConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles, Ticker clock) {
        this(config, clusterRoles, new ConsumerQuerySlots(), clock);
    }

    MessageConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles,
                               ConsumerQuerySlots slots, Ticker clock) {
        super(config);
        this.config = config;
        this.clusterRoles = clusterRoles;
        this.slots = slots;
        this.clock = clock;
        previews = CacheBuilder.newBuilder().ticker(clock).maximumSize(128).expireAfterWrite(60, SECONDS).build();
    }

    @Override
    public ResponseData<Result> query(Query query) {
        var grants = clusterRoles.requireClusterAccess(ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId());
        if (query.topic() == null || query.topic().isBlank() || query.partition() == null || query.partition() < 0
                || query.offset() == null || query.offset() < 0) {
            return ResponseData.create(Result.class).failed("请指定有效的 Topic、分区和消息偏移");
        }
        boolean hasGroup = query.groupId() != null && !query.groupId().isBlank();
        if ((query.all() && query.groupId() != null)
                || (!query.all() && (!hasGroup || query.confirmationToken() != null))) {
            return ResponseData.create(Result.class).failed("请输入消费组 ID 或选择查询全部消费组");
        }
        return execute(query, false, grants);
    }

    @Override
    public void populateLegacyConsumers(MessageDetailVO detail) {
        // 旧详情只包含在目标分区有提交记录的组，任何查询失败均不能阻止消息内容返回。
        var query = new Query(detail.getTopic(), detail.getPartition(), detail.getOffset(), null, true, null);
        var response = execute(query, true, Set.of());
        var rows = new ArrayList<MessageDetailVO.ConsumerVO>();
        if (response.getCode() == ResponseData.SUCCESS_CODE) {
            var result = response.getData();
            detail.setConsumerWarning(result.warning());
            for (Row row : result.rows()) {
                if (row.committedOffset() == null) {
                    continue;
                }
                var consumer = new MessageDetailVO.ConsumerVO();
                consumer.setGroupId(row.groupId());
                consumer.setStatus(row.status());
                rows.add(consumer);
            }
        } else {
            detail.setConsumerWarning(response.getMsg());
        }
        detail.setConsumers(rows);
    }

    private ResponseData<Result> execute(Query query, boolean legacy, Set<Long> grants) {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        var permit = slots.tryAcquire(context.getClusterInfoId());
        var response = ResponseData.create(Result.class);
        if (permit == null) {
            return response.failed("当前集群的消费状态查询繁忙，请稍后重试");
        }
        try {
            long start = clock.read();
            var tp = new TopicPartition(query.topic(), query.partition());
            var scope = query.all() && !legacy ? new Scope(ConsumerQueryScope.current(grants), tp, query.offset()) : null;
            long budget = MILLISECONDS.toNanos(TIMEOUT_MS);
            List<String> selected;
            if (!query.all()) {
                selected = List.of(query.groupId());
            } else if (query.confirmationToken() != null) {
                // 一次性确认，只能继续本次预检，不能由浏览器提交组列表或组数。
                var preview = previews.asMap().remove(query.confirmationToken());
                if (preview == null || !preview.scope().equals(scope)) {
                    return response.failed("确认已失效，请重新查询全部消费组");
                }
                selected = preview.groups();
                budget = preview.remainingNanos();
            } else {
                selected = null;
            }
            long deadline = start + budget;
            return withAdminClient(admin -> {
                var ids = selected;
                if (ids == null) {
                    ids = listConsumerGroups(admin, deadline, clock);
                    if (ids.size() > MAX_GROUPS) {
                        return response.failed("可见消费组共 " + ids.size() + " 个，超过查询上限 " + MAX_GROUPS + "，请指定消费组");
                    }
                    if (!legacy && ids.size() >= config.getConsumerConfirmThreshold()) {
                        String token = UUID.randomUUID().toString();
                        previews.put(token, new Preview(scope, ids, deadline - clock.read()));
                        return response.data(new Result(ids.size(), token, List.of(), null)).success();
                    }
                }
                return response.data(readOffsets(admin, ids, tp, query.offset(), query.all() && !legacy, deadline)).success();
            });
        } catch (RuntimeException e) {
            return response.failed("消费状态查询失败，" + reason(e));
        } finally {
            permit.release();
        }
    }

    private List<TopicPartition> topicPartitions(Admin admin, TopicPartition tp, long deadline) {
        var partitions = new ArrayList<>(describeTopicPartitions(admin, tp.topic(), deadline, clock));
        // 首批包含消息所在分区。一旦确认该组与 Topic 相关，就无需再查后面的分区。
        int current = partitions.indexOf(tp);
        if (current < 0) {
            throw new UnknownTopicOrPartitionException();
        }
        Collections.swap(partitions, 0, current);
        return partitions;
    }

    private Result readOffsets(Admin admin, List<String> groups, TopicPartition tp, long offset,
                               boolean filterByTopic, long deadline) {
        if (groups.isEmpty()) {
            return new Result(0, null, List.of(), null);
        }
        var partitions = filterByTopic ? topicPartitions(admin, tp, deadline) : List.of(tp);
        var progress = groups.stream().map(GroupProgress::new).toList();
        int batchSize = groupBatchSize(partitions.size());
        String stopped = null;
        // 旧 Broker 可能被客户端自动降级成逐组请求，同一时刻只提交一批。
        try {
            for (int i = 0; i < progress.size(); i += batchSize) {
                var batch = progress.subList(i, Math.min(i + batchSize, progress.size()));
                readBatch(admin, batch, partitions, tp, deadline);
            }
        } catch (RuntimeException e) {
            stopped = reason(e);
        }
        var rows = new ArrayList<Row>();
        int failed = 0, pending = 0;
        for (var group : progress) {
            if (group.error != null) {
                failed++;
            } else if (!group.done) {
                pending++;
            }
            // 未确认关联的失败组只计入告警，不把无关组 ID 返回给页面。
            if (group.done && (!filterByTopic || group.related)) {
                rows.add(group.row(offset));
            }
        }
        String warning = failed == 0 && pending == 0 ? null :
                "查询不完整，" + failed + " 个组失败，" + pending + " 个组未查完" + (stopped == null ? "" : "（" + stopped + "）");
        return new Result(groups.size(), null, rows, warning);
    }

    private void readBatch(Admin admin, List<GroupProgress> groups, List<TopicPartition> partitions,
                           TopicPartition tp, long deadline) {
        for (int i = 0; i < partitions.size(); i += PARTITIONS_PER_BATCH) {
            int end = Math.min(i + PARTITIONS_PER_BATCH, partitions.size());
            var slice = partitions.subList(i, end);
            var spec = new ListConsumerGroupOffsetsSpec().topicPartitions(slice);
            var requests = new LinkedHashMap<String, ListConsumerGroupOffsetsSpec>();
            for (var group : groups) {
                if (!group.done) {
                    requests.put(group.id, spec);
                }
            }
            if (requests.isEmpty()) {
                return;
            }
            var result = admin.listConsumerGroupOffsets(requests,
                    new ListConsumerGroupOffsetsOptions().timeoutMs(timeoutMs(deadline, clock)));
            for (var group : groups) {
                if (group.done) {
                    continue;
                }
                try {
                    var offsets = await(result.partitionsToOffsetAndMetadata(group.id), deadline, clock);
                    group.accept(offsets, slice, tp, end == partitions.size());
                } catch (RuntimeException e) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw e;
                    }
                    group.error = reason(e);
                    group.done = true;
                }
            }
        }
    }

    private static final class GroupProgress {
        final String id;
        Long committed;
        boolean related;
        boolean done;
        boolean missingPartition;
        String error;

        GroupProgress(String id) {
            this.id = id;
        }

        void accept(Map<TopicPartition, OffsetAndMetadata> offsets, List<TopicPartition> requested,
                    TopicPartition current, boolean last) {
            for (var partition : requested) {
                var metadata = offsets.get(partition);
                if (metadata != null) {
                    related = true;
                    if (partition.equals(current)) {
                        committed = metadata.offset();
                    }
                } else if (!offsets.containsKey(partition)) {
                    // Kafka Admin 会跳过分区级错误，只有显式 null 才能认定无提交。
                    missingPartition = true;
                    if (partition.equals(current)) {
                        error = "未返回当前分区的位点";
                    }
                }
            }
            done = related || last;
            if (last && !related && missingPartition) {
                error = "部分分区位点未返回";
            }
        }

        Row row(long offset) {
            if (committed != null) {
                return new Row(id, committed > offset ? "consumed" : "unconsume", committed.toString(), null);
            }
            if (error != null) {
                return new Row(id, "failed", null, error);
            }
            return new Row(id, "no_commit", null, null);
        }
    }
}
