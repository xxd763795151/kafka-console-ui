package io.github.xxd763795151.kcu.service.impl;

import com.google.common.base.Ticker;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.service.TopicConsumerService;
import io.github.xxd763795151.kcu.service.impl.TopicSubscriptionCache.Result;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import static io.github.xxd763795151.kcu.service.impl.ConsumerBatchQueries.*;
import static java.util.concurrent.TimeUnit.MILLISECONDS;

/**
 * Topic 消费详情按需批量查询：冷缓存分批按目标 Topic 分区扫描可见消费组并复用已取得的提交位点，
 * 缓存命中时仅刷新候选组进度；仅对相关组查询成员分配，按目标分区去重查询末端位点并计算 Lag。
 */
@Service
public class TopicConsumerServiceImpl extends KafkaConsole implements TopicConsumerService {
    private final ClusterRoleRelationService clusterRoles;
    private final Ticker clock;
    private final TopicSubscriptionCache subscriptions;

    @Autowired
    public TopicConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles, ConsumerQuerySlots slots) {
        this(config, clusterRoles, slots, Ticker.systemTicker());
    }

    TopicConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles, Ticker clock) {
        this(config, clusterRoles, new ConsumerQuerySlots(), clock);
    }

    TopicConsumerServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles,
                             ConsumerQuerySlots slots, Ticker clock) {
        super(config);
        this.clusterRoles = clusterRoles;
        this.clock = clock;
        this.subscriptions = new TopicSubscriptionCache(clock, slots);
    }

    @Override
    public ResponseData<Detail> getTopicConsumerDetail(String topic, boolean refresh) {
        var result = query(topic, refresh, true);
        var response = ResponseData.create(Detail.class);
        return result.error() == null ? response.data(result.detail()).success() : response.failed(result.error());
    }

    @Override
    public ResponseData<Set<String>> getSubscribedGroups(String topic) {
        var result = query(topic, false, false);
        var response = new ResponseData<Set<String>>();
        if (result.error() != null) {
            return response.failed(result.error());
        }
        if (result.warning() != null && result.ids().isEmpty()) {
            return response.failed(result.warning());
        }
        response.data(new LinkedHashSet<>(result.ids()));
        return result.warning() == null ? response.success() : response.success(result.warning());
    }

    private Result query(String topic, boolean refresh, boolean details) {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        var grants = clusterRoles.requireClusterAccess(context.getClusterInfoId());
        if (topic == null || topic.isBlank()) {
            return Result.failed("请指定有效的 Topic");
        }
        try {
            long deadline = clock.read() + MILLISECONDS.toNanos(TIMEOUT_MS);
            var key = new TopicSubscriptionCache.Key(ConsumerQueryScope.current(grants), topic);
            return subscriptions.query(key, refresh, details, deadline, load ->
                    withAdminClient(admin -> loadSubscriptions(admin, topic, load, deadline)));
        } catch (RuntimeException e) {
            return Result.failed("查询 Topic 消费详情失败，" + reason(e));
        }
    }

    private Result loadSubscriptions(Admin admin, String topic, TopicSubscriptionCache.Load load, long deadline) {
        var partitions = describeTopicPartitions(admin, topic, deadline, clock);
        if (partitions.isEmpty()) {
            return Result.failed("未获取到 Topic 分区，无法确认消费组");
        }
        var candidates = load.candidates();
        boolean fromCache = candidates != null;
        if (!fromCache) {
            candidates = listConsumerGroups(admin, deadline, clock);
            if (candidates.size() > MAX_GROUPS) {
                return Result.failed("可见消费组共 " + candidates.size() + " 个，超过查询上限 " + MAX_GROUPS
                        + "，暂不支持全量扫描；请在消费组页按组 ID 查看");
            }
        }
        var scan = scanCommittedOffsets(admin, candidates, partitions, fromCache, deadline);
        var related = scan.related();
        var ids = related.stream().map(g -> g.id).toList();
        var idsOnly = new Result(ids, null, buildTopWarning(scan, List.of(), 0), null);
        if (related.isEmpty() && idsOnly.warning() == null) {
            checkRemainingMs(deadline, clock);
        }
        if (subscriptions.finishIfIdsOnly(load, idsOnly, deadline)) {
            return idsOnly;
        }

        var members = related.isEmpty() ? MemberResult.EMPTY : describeMembers(admin, topic, related, deadline);
        var endOffsets = related.isEmpty() ? EndOffsetResult.EMPTY : fetchEndOffsets(admin, related, deadline);
        var detail = assembleDetail(topic, fromCache, partitions.size(), candidates.size(), scan, members, endOffsets);
        return new Result(ids, detail, detail.warning(), null);
    }

    private OffsetScanResult scanCommittedOffsets(Admin admin, List<String> candidates,
                                                  List<TopicPartition> partitions, boolean fromCache, long deadline) {
        var progress = candidates.stream().map(GroupOffsetScan::new).toList();
        int batchSize = groupBatchSize(partitions.size());
        String stopped = null;
        try {
            for (int i = 0; i < progress.size(); i += batchSize) {
                var batch = progress.subList(i, Math.min(i + batchSize, progress.size()));
                scanBatch(admin, batch, partitions, fromCache, deadline);
            }
        } catch (RuntimeException e) {
            if (isInterrupted(e)) {
                throw e;
            }
            stopped = reason(e);
        }
        var related = new ArrayList<GroupOffsetScan>();
        int failed = 0;
        int pending = 0;
        int incompleteRelated = 0;
        String failureReason = stopped;
        for (var group : progress) {
            if (!group.committed.isEmpty()) {
                if (!group.finished) {
                    group.markRemainingMissing(partitions, stopped);
                }
                if (!group.isComplete()) {
                    incompleteRelated++;
                }
                related.add(group);
            } else if (group.offsetError != null || !group.missingPartitions.isEmpty()) {
                failed++;
                if (failureReason == null) {
                    failureReason = group.offsetError;
                }
            } else if (!group.finished) {
                pending++;
            }
        }
        return new OffsetScanResult(related, failed, pending, incompleteRelated, failureReason);
    }

    private void scanBatch(Admin admin, List<GroupOffsetScan> groups, List<TopicPartition> partitions,
                           boolean fromCache, long deadline) {
        for (int i = 0; i < partitions.size(); i += PARTITIONS_PER_BATCH) {
            int end = Math.min(i + PARTITIONS_PER_BATCH, partitions.size());
            var slice = partitions.subList(i, end);
            var spec = new ListConsumerGroupOffsetsSpec().topicPartitions(slice);
            var requests = new LinkedHashMap<String, ListConsumerGroupOffsetsSpec>();
            for (var group : groups) {
                if (group.offsetError == null && !group.finished) {
                    requests.put(group.id, spec);
                }
            }
            if (requests.isEmpty()) {
                return;
            }
            var result = admin.listConsumerGroupOffsets(requests,
                    new ListConsumerGroupOffsetsOptions().timeoutMs(timeoutMs(deadline, clock)));
            for (var group : groups) {
                if (!requests.containsKey(group.id)) {
                    continue;
                }
                try {
                    var offsets = await(result.partitionsToOffsetAndMetadata(group.id), deadline, clock);
                    for (var tp : slice) {
                        var metadata = offsets.get(tp);
                        if (metadata != null) {
                            group.committed.put(tp, metadata.offset());
                        } else if (!offsets.containsKey(tp)) {
                            // Kafka Admin 会跳过分区级错误，只有显式 null 才能确认该分区无提交记录。
                            group.missingPartitions.add(tp.partition());
                        }
                    }
                    group.completedPartitions = end;
                    if (end == partitions.size()) {
                        group.finished = true;
                    }
                } catch (RuntimeException e) {
                    if (isInterrupted(e)) {
                        throw e;
                    }
                    if (fromCache && group.committed.isEmpty() && rootCause(e) instanceof GroupIdNotFoundException) {
                        group.finished = true;
                    } else {
                        group.markRemainingMissing(partitions, reason(e));
                    }
                }
            }
        }
    }

    private MemberResult describeMembers(Admin admin, String topic, List<GroupOffsetScan> related, long deadline) {
        var assignments = new HashMap<String, Map<TopicPartition, MemberDescription>>();
        var warnings = new HashMap<String, String>();
        String stopped = null;
        try {
            for (int i = 0; i < related.size(); i += GROUP_BATCH_SIZE) {
                var batch = related.subList(i, Math.min(i + GROUP_BATCH_SIZE, related.size()));
                var ids = batch.stream().map(g -> g.id).toList();
                var result = admin.describeConsumerGroups(ids,
                        new DescribeConsumerGroupsOptions().timeoutMs(timeoutMs(deadline, clock)));
                for (var group : batch) {
                    var future = result.describedGroups().get(group.id);
                    if (future == null) {
                        warnings.put(group.id, "成员信息不可用（未返回组详情）");
                        continue;
                    }
                    try {
                        var desc = await(future, deadline, clock);
                        var groupAssignments = new HashMap<TopicPartition, MemberDescription>();
                        for (var member : desc.members()) {
                            for (var tp : member.assignment().topicPartitions()) {
                                if (topic.equals(tp.topic())) {
                                    groupAssignments.put(tp, member);
                                }
                            }
                        }
                        assignments.put(group.id, groupAssignments);
                    } catch (RuntimeException e) {
                        if (isInterrupted(e)) {
                            throw e;
                        }
                        warnings.put(group.id, "成员信息不可用（" + reason(e) + "）");
                    }
                }
            }
        } catch (RuntimeException e) {
            if (isInterrupted(e)) {
                throw e;
            }
            stopped = reason(e);
        }
        if (stopped != null) {
            for (var group : related) {
                if (!assignments.containsKey(group.id) && !warnings.containsKey(group.id)) {
                    warnings.put(group.id, "成员信息未查完（" + stopped + "）");
                }
            }
        }
        return new MemberResult(assignments, warnings);
    }

    private EndOffsetResult fetchEndOffsets(Admin admin, List<GroupOffsetScan> related, long deadline) {
        var targetPartitions = new TreeSet<TopicPartition>(Comparator.comparingInt(TopicPartition::partition));
        for (var group : related) {
            targetPartitions.addAll(group.committed.keySet());
        }
        if (targetPartitions.isEmpty()) {
            return EndOffsetResult.EMPTY;
        }
        var ordered = new ArrayList<>(targetPartitions);
        var offsets = new HashMap<TopicPartition, Long>();
        var errors = new TreeMap<Integer, String>();
        String stopped = null;
        try {
            for (int i = 0; i < ordered.size(); i += LIST_OFFSETS_BATCH_SIZE) {
                var slice = ordered.subList(i, Math.min(i + LIST_OFFSETS_BATCH_SIZE, ordered.size()));
                var request = new LinkedHashMap<TopicPartition, OffsetSpec>(slice.size());
                for (var tp : slice) {
                    request.put(tp, OffsetSpec.latest());
                }
                var result = admin.listOffsets(request, new ListOffsetsOptions().timeoutMs(timeoutMs(deadline, clock)));
                for (var tp : slice) {
                    try {
                        var info = await(result.partitionResult(tp), deadline, clock);
                        if (info != null && info.offset() >= 0) {
                            offsets.put(tp, info.offset());
                        } else {
                            errors.put(tp.partition(), "末端位点不可用");
                        }
                    } catch (RuntimeException e) {
                        if (isInterrupted(e)) {
                            throw e;
                        }
                        errors.put(tp.partition(), reason(e));
                    }
                }
            }
        } catch (RuntimeException e) {
            if (isInterrupted(e)) {
                throw e;
            }
            stopped = reason(e);
        }
        if (stopped != null) {
            for (var tp : ordered) {
                if (!offsets.containsKey(tp) && !errors.containsKey(tp.partition())) {
                    errors.put(tp.partition(), stopped);
                }
            }
        }
        return new EndOffsetResult(offsets, errors);
    }

    private Detail assembleDetail(String topic, boolean fromCache, int totalPartitions, int visibleGroups,
                                  OffsetScanResult scan, MemberResult members, EndOffsetResult endOffsets) {
        var groupDetails = new ArrayList<GroupDetail>(scan.related().size());
        for (var group : scan.related()) {
            var assignments = members.assignments().getOrDefault(group.id, Collections.emptyMap());
            var rows = new ArrayList<PartitionDetail>(group.committed.size());
            var missingEnd = new ArrayList<Integer>();
            long knownLagSum = 0L;
            int knownLagCount = 0;
            for (var entry : group.committed.entrySet()) {
                var tp = entry.getKey();
                long committed = entry.getValue();
                Long endOffset = endOffsets.offsets().get(tp);
                Long rowLag = endOffset == null ? null : endOffset - committed;
                String rowError = null;
                if (rowLag != null) {
                    knownLagSum += rowLag;
                    knownLagCount++;
                } else {
                    missingEnd.add(tp.partition());
                    rowError = endOffsets.errors().getOrDefault(tp.partition(), "末端位点不可用");
                }
                var member = assignments.get(tp);
                rows.add(new PartitionDetail(
                        tp.topic(),
                        tp.partition(),
                        group.id,
                        committed,
                        Long.toString(committed),
                        endOffset,
                        rowLag,
                        member == null ? "" : nullToEmpty(member.consumerId()),
                        member == null ? "" : nullToEmpty(member.clientId()),
                        member == null ? "" : nullToEmpty(member.host()),
                        rowError
                ));
            }
            var missingCommitted = List.copyOf(group.missingPartitions);
            var missingEndList = List.copyOf(missingEnd);
            boolean lagComplete = group.isComplete() && missingEndList.isEmpty();
            Long totalLag = lagComplete ? knownLagSum : null;
            Long partialLag = (!lagComplete && knownLagCount > 0) ? knownLagSum : null;
            String memberWarning = members.warnings().get(group.id);
            String groupWarning = buildGroupWarning(missingCommitted, group.offsetError, missingEndList, memberWarning);
            groupDetails.add(new GroupDetail(
                    group.id,
                    List.copyOf(rows),
                    totalLag,
                    lagComplete,
                    partialLag,
                    missingCommitted,
                    missingEndList,
                    memberWarning,
                    groupWarning
            ));
        }
        var missingEndAll = List.copyOf(endOffsets.errors().keySet());
        String topWarning = buildTopWarning(scan, missingEndAll, members.warnings().size());
        return new Detail(topic, fromCache, totalPartitions, visibleGroups, groupDetails.size(),
                List.copyOf(groupDetails), missingEndAll, topWarning);
    }

    private static String buildGroupWarning(List<Integer> missingCommitted, String offsetError,
                                            List<Integer> missingEnd, String memberWarning) {
        var parts = new ArrayList<String>();
        if (!missingCommitted.isEmpty()) {
            parts.add("分区 " + formatPartitions(missingCommitted) + " 提交位点未获取"
                    + (offsetError == null ? "" : "（" + offsetError + "）") + "，无法计算完整积压");
        } else if (offsetError != null) {
            parts.add("部分提交位点未获取（" + offsetError + "），无法计算完整积压");
        }
        if (!missingEnd.isEmpty()) {
            parts.add("分区 " + formatPartitions(missingEnd) + " 末端位点不可用，无法计算完整积压");
        }
        if (memberWarning != null) {
            parts.add(memberWarning);
        }
        return parts.isEmpty() ? null : String.join("；", parts);
    }

    private static String buildTopWarning(OffsetScanResult scan, List<Integer> missingEndAll, int failedMembers) {
        var parts = new ArrayList<String>();
        if (scan.failedGroups() > 0 || scan.pendingGroups() > 0) {
            parts.add("消费组扫描不完整（" + scan.failedGroups() + " 个组失败，" + scan.pendingGroups() + " 个组未查完"
                    + (scan.failureReason() == null ? "" : "：" + scan.failureReason()) + "）");
        }
        if (scan.incompleteRelatedGroups() > 0) {
            parts.add(scan.incompleteRelatedGroups() + " 个相关组部分分区提交位点未获取");
        }
        if (!missingEndAll.isEmpty()) {
            parts.add("分区 " + formatPartitions(missingEndAll) + " 末端位点不可用，相关组未合计完整积压");
        }
        if (failedMembers > 0) {
            parts.add(failedMembers + " 个相关组成员信息不可用");
        }
        return parts.isEmpty() ? null : String.join("；", parts);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static Throwable rootCause(Throwable e) {
        while ((e instanceof CompletionException || e instanceof ExecutionException) && e.getCause() != null) {
            e = e.getCause();
        }
        return e;
    }

    private static boolean isInterrupted(Throwable e) {
        return Thread.currentThread().isInterrupted() || rootCause(e) instanceof InterruptedException;
    }

    private static final class GroupOffsetScan {
        final String id;
        final Map<TopicPartition, Long> committed = new TreeMap<>(Comparator.comparingInt(TopicPartition::partition));
        final Set<Integer> missingPartitions = new TreeSet<>();
        int completedPartitions;
        boolean finished;
        String offsetError;

        GroupOffsetScan(String id) {
            this.id = id;
        }

        void markRemainingMissing(List<TopicPartition> partitions, String error) {
            if (this.offsetError == null && error != null) {
                this.offsetError = error;
            }
            for (int i = completedPartitions; i < partitions.size(); i++) {
                missingPartitions.add(partitions.get(i).partition());
            }
        }

        boolean isComplete() {
            return finished && offsetError == null && missingPartitions.isEmpty();
        }
    }

    private record OffsetScanResult(
            List<GroupOffsetScan> related,
            int failedGroups,
            int pendingGroups,
            int incompleteRelatedGroups,
            String failureReason
    ) {}

    private record MemberResult(
            Map<String, Map<TopicPartition, MemberDescription>> assignments,
            Map<String, String> warnings
    ) {
        static final MemberResult EMPTY = new MemberResult(Collections.emptyMap(), Collections.emptyMap());
    }

    private record EndOffsetResult(
            Map<TopicPartition, Long> offsets,
            Map<Integer, String> errors
    ) {
        static final EndOffsetResult EMPTY = new EndOffsetResult(Collections.emptyMap(), Collections.emptyMap());
    }
}
