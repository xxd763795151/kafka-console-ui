package com.xuxd.kafka.console.service.impl;

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.collect.MapMaker;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.vo.MessageDetailVO;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import com.xuxd.kafka.console.filter.CredentialsContext;
import com.xuxd.kafka.console.service.ClusterRoleRelationService;
import com.xuxd.kafka.console.service.MessageConsumerService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import kafka.console.ClientCacheKey;
import kafka.console.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.*;

@Service
public class MessageConsumerServiceImpl extends KafkaConsole implements MessageConsumerService {
    private static final int MAX_GROUPS = 1000;
    private static final int BATCH_SIZE = 20;
    private static final int PARTITIONS_PER_BATCH = 50;
    private static final int MAX_CONCURRENT = 2;
    private static final int TIMEOUT_MS = 10_000;

    private final KafkaConfig config;
    private final ClusterRoleRelationService clusterRoles;
    private final ConcurrentMap<Long, Semaphore> slots = new MapMaker().weakValues().makeMap();
    private final Cache<String, Preview> previews;
    private final Ticker clock;

    private record Scope(ClientCacheKey connection, String username, Set<Long> roles, TopicPartition partition, long offset) {
        static Scope current(TopicPartition tp, long offset) {
            var user = CredentialsContext.get();
            return new Scope(ClientCacheKey.current(new Properties()), user == null ? null : user.getUsername(),
                    user == null || user.getRoleIdList() == null ? Set.of() : Set.copyOf(user.getRoleIdList()), tp, offset);
        }
    }

    private record Preview(Scope scope, List<String> groups, long remainingNanos) {}

    @Autowired
    public MessageConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles) {
        this(config, clusterRoles, Ticker.systemTicker());
    }

    MessageConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles, Ticker clock) {
        super(config);
        this.config = config;
        this.clusterRoles = clusterRoles;
        this.clock = clock;
        previews = CacheBuilder.newBuilder().ticker(clock).maximumSize(128).expireAfterWrite(60, SECONDS).build();
    }

    @Override
    public ResponseData<Result> query(Query query) {
        clusterRoles.requireClusterAccess(ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId());
        if (query.topic() == null || query.topic().isBlank() || query.partition() == null || query.partition() < 0
                || query.offset() == null || query.offset() < 0) {
            return ResponseData.create(Result.class).failed("请指定有效的 Topic、分区和消息偏移");
        }
        boolean hasGroup = query.groupId() != null && !query.groupId().isBlank();
        if ((query.all() && query.groupId() != null)
                || (!query.all() && (!hasGroup || query.confirmationToken() != null))) {
            return ResponseData.create(Result.class).failed("请输入消费组 ID 或选择查询全部消费组");
        }
        return execute(query, false);
    }

    @Override
    public void populateLegacyConsumers(MessageDetailVO detail) {
        // 旧详情只包含在目标分区有提交记录的组，任何查询失败均不能阻止消息内容返回。
        var response = execute(new Query(detail.getTopic(), detail.getPartition(), detail.getOffset(), null, true, null), true);
        var rows = new ArrayList<MessageDetailVO.ConsumerVO>();
        if (response.getCode() == ResponseData.SUCCESS_CODE) {
            var result = response.getData();
            detail.setConsumerWarning(result.warning());
            for (Row row : result.rows()) {
                if (row.committedOffset() == null) continue;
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

    private ResponseData<Result> execute(Query query, boolean legacy) {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        var permit = slots.computeIfAbsent(context.getClusterInfoId(), id -> new Semaphore(MAX_CONCURRENT));
        var response = ResponseData.create(Result.class);
        if (!permit.tryAcquire()) {
            return response.failed("当前集群的消费状态查询繁忙，请稍后重试");
        }
        try {
            long start = clock.read();
            var tp = new TopicPartition(query.topic(), query.partition());
            long budget = MILLISECONDS.toNanos(TIMEOUT_MS);
            List<String> selected;
            if (!query.all()) {
                selected = List.of(query.groupId());
            } else if (query.confirmationToken() != null) {
                // 一次性确认，只能继续本次预检，不能由浏览器提交组列表或组数。
                var preview = previews.asMap().remove(query.confirmationToken());
                if (preview == null || !preview.scope().equals(Scope.current(tp, query.offset()))) {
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
                    var visible = listGroups(admin, deadline);
                    if (visible.size() > MAX_GROUPS) {
                        return response.failed("可见消费组共 " + visible.size() + " 个，超过查询上限 " + MAX_GROUPS + "，请指定消费组");
                    }
                    ids = visible.stream().sorted().toList();
                    if (!legacy && ids.size() >= config.getConsumerConfirmThreshold()) {
                        String token = UUID.randomUUID().toString();
                        previews.put(token, new Preview(Scope.current(tp, query.offset()), ids, deadline - clock.read()));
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

    private Set<String> listGroups(Admin admin, long deadline) {
        var options = ListGroupsOptions.forConsumerGroups().timeoutMs(timeout(deadline));
        // all() 在任一 Broker 失败时整体失败，避免用不完整的数量跳过二次确认。
        Set<String> ids = new HashSet<>();
        for (var group : await(admin.listGroups(options).all(), deadline)) {
            ids.add(group.groupId());
        }
        checkRemaining(deadline);
        return ids;
    }

    private List<TopicPartition> topicPartitions(Admin admin, TopicPartition tp, long deadline) {
        var options = new DescribeTopicsOptions().timeoutMs(timeout(deadline));
        var topic = await(admin.describeTopics(List.of(tp.topic()), options).topicNameValues().get(tp.topic()), deadline);
        var partitions = new ArrayList<TopicPartition>();
        for (var info : topic.partitions()) {
            partitions.add(new TopicPartition(tp.topic(), info.partition()));
        }
        // 首批包含消息所在分区。一旦确认该组与 Topic 相关，就无需再查后面的分区。
        int current = partitions.indexOf(tp);
        if (current < 0) throw new UnknownTopicOrPartitionException();
        Collections.swap(partitions, 0, current);
        return partitions;
    }

    private Result readOffsets(Admin admin, List<String> groups, TopicPartition tp, long offset,
                               boolean filterByTopic, long deadline) {
        if (groups.isEmpty()) return new Result(0, null, List.of(), null);
        var partitions = filterByTopic ? topicPartitions(admin, tp, deadline) : List.of(tp);
        var progress = groups.stream().map(GroupProgress::new).toList();
        String stopped = null;
        // 旧 Broker 可能被客户端自动降级成逐组请求，同一时刻只提交一批。
        try {
            for (int i = 0; i < progress.size(); i += BATCH_SIZE) {
                var batch = progress.subList(i, Math.min(i + BATCH_SIZE, progress.size()));
                readBatch(admin, batch, partitions, tp, deadline);
            }
        } catch (RuntimeException e) {
            stopped = reason(e);
        }
        var rows = new ArrayList<Row>();
        int failed = 0, pending = 0;
        for (var group : progress) {
            if (group.error != null) failed++;
            else if (!group.done) pending++;
            // 未确认关联的失败组只计入告警，不把无关组 ID 返回给页面。
            if (group.done && (!filterByTopic || group.related)) rows.add(group.row(offset));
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
                if (!group.done) requests.put(group.id, spec);
            }
            if (requests.isEmpty()) return;
            var result = admin.listConsumerGroupOffsets(requests, new ListConsumerGroupOffsetsOptions().timeoutMs(timeout(deadline)));
            for (var group : groups) {
                if (group.done) continue;
                try {
                    var offsets = await(result.partitionsToOffsetAndMetadata(group.id), deadline);
                    group.accept(offsets, slice, tp, end == partitions.size());
                } catch (RuntimeException e) {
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
                    if (partition.equals(current)) committed = metadata.offset();
                } else if (!offsets.containsKey(partition)) {
                    // Kafka Admin 会跳过分区级错误，只有显式 null 才能认定无提交。
                    missingPartition = true;
                    if (partition.equals(current)) error = "未返回当前分区的位点";
                }
            }
            done = related || last;
            if (last && !related && missingPartition) error = "部分分区位点未返回";
        }

        Row row(long offset) {
            if (committed != null) {
                return new Row(id, committed > offset ? "consumed" : "unconsume", committed.toString(), null);
            }
            if (error != null) return new Row(id, "failed", null, error);
            return new Row(id, "no_commit", null, null);
        }
    }

    private int timeout(long deadline) {
        return Math.min(checkRemaining(deadline), ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs());
    }

    private int checkRemaining(long deadline) {
        if (Thread.currentThread().isInterrupted()) throw new CompletionException(new InterruptedException());
        long remaining = NANOSECONDS.toMillis(deadline - clock.read());
        if (remaining <= 0) throw new CompletionException(new TimeoutException());
        return (int) remaining;
    }

    private <T> T await(KafkaFuture<T> future, long deadline) {
        try {
            // 某个组耗尽时间后，同批其他已完成的结果仍可读取。
            return future.get(Math.max(0, deadline - clock.read()), NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new CompletionException(e);
        }
    }

    private static String reason(Throwable e) {
        while ((e instanceof CompletionException || e instanceof ExecutionException) && e.getCause() != null) {
            e = e.getCause();
        }
        if (e instanceof InterruptedException) return "查询已中断";
        if (e instanceof TimeoutException) return "查询超时";
        return KafkaAdminResults.reason(e);
    }
}
