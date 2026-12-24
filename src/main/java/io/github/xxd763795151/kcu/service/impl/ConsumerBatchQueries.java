package io.github.xxd763795151.kcu.service.impl;

import com.google.common.base.Ticker;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeTopicsOptions;
import org.apache.kafka.clients.admin.ListGroupsOptions;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;

import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

import static java.util.concurrent.TimeUnit.NANOSECONDS;

/**
 * D1（消息详情消费状态）与 D2（Topic 消费详情）共用的批量查询限制、时间预算与基础 Admin 读取。
 */
final class ConsumerBatchQueries {
    static final int MAX_GROUPS = 1000;
    static final int GROUP_BATCH_SIZE = 20;
    static final int PARTITIONS_PER_BATCH = 50;
    static final int MAX_GROUP_PARTITIONS_PER_BATCH = 1000;
    static final int LIST_OFFSETS_BATCH_SIZE = 100;
    static final int MAX_CONCURRENT = 2;
    static final int TIMEOUT_MS = 10_000;

    private ConsumerBatchQueries() {}

    static List<String> listConsumerGroups(Admin admin, long deadline, Ticker clock) {
        var options = ListGroupsOptions.forConsumerGroups().timeoutMs(timeoutMs(deadline, clock));
        // all() 在任一 Broker 失败时整体失败，避免用不完整的组列表误判范围或写入缓存。
        Set<String> ids = new HashSet<>();
        for (var group : await(admin.listGroups(options).all(), deadline, clock)) {
            ids.add(group.groupId());
        }
        checkRemainingMs(deadline, clock);
        return ids.stream().sorted().toList();
    }

    static List<TopicPartition> describeTopicPartitions(Admin admin, String topic, long deadline, Ticker clock) {
        var options = new DescribeTopicsOptions().timeoutMs(timeoutMs(deadline, clock));
        var future = admin.describeTopics(List.of(topic), options).topicNameValues().get(topic);
        if (future == null) {
            throw new UnknownTopicOrPartitionException();
        }
        var description = await(future, deadline, clock);
        var partitions = new ArrayList<TopicPartition>(description.partitions().size());
        for (var info : description.partitions()) {
            partitions.add(new TopicPartition(topic, info.partition()));
        }
        partitions.sort(Comparator.comparingInt(TopicPartition::partition));
        return partitions;
    }

    static int groupBatchSize(int partitionCount) {
        int slice = Math.max(1, Math.min(PARTITIONS_PER_BATCH, partitionCount));
        return Math.max(1, Math.min(GROUP_BATCH_SIZE, MAX_GROUP_PARTITIONS_PER_BATCH / slice));
    }

    static int timeoutMs(long deadline, Ticker clock) {
        return Math.min(checkRemainingMs(deadline, clock), ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs());
    }

    static int checkRemainingMs(long deadline, Ticker clock) {
        if (Thread.currentThread().isInterrupted()) {
            throw new CompletionException(new InterruptedException());
        }
        long remaining = NANOSECONDS.toMillis(deadline - clock.read());
        if (remaining <= 0) {
            throw new CompletionException(new TimeoutException());
        }
        return (int) remaining;
    }

    static <T> T await(KafkaFuture<T> future, long deadline, Ticker clock) {
        try {
            // 某个项耗尽时间后，同批其他已完成的结果仍可立即读取。
            return future.get(Math.max(0, deadline - clock.read()), NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new CompletionException(e);
        }
    }

    static String reason(Throwable e) {
        while ((e instanceof CompletionException || e instanceof ExecutionException) && e.getCause() != null) {
            e = e.getCause();
        }
        if (e instanceof InterruptedException) {
            return "查询已中断";
        }
        if (e instanceof TimeoutException) {
            return "查询超时";
        }
        return KafkaAdminResults.reason(e);
    }

    static String formatPartitions(Collection<Integer> partitions) {
        if (partitions == null || partitions.isEmpty()) {
            return "";
        }
        var sorted = new ArrayList<>(new TreeSet<>(partitions));
        var out = new StringBuilder();
        int start = sorted.get(0);
        int prev = start;
        for (int i = 1; i < sorted.size(); i++) {
            int cur = sorted.get(i);
            if (cur == prev + 1) {
                prev = cur;
            } else {
                appendRange(out, start, prev);
                start = cur;
                prev = cur;
            }
        }
        appendRange(out, start, prev);
        return out.toString();
    }

    private static void appendRange(StringBuilder out, int start, int end) {
        if (out.length() > 0) {
            out.append(", ");
        }
        out.append(start);
        if (end > start) {
            out.append('-').append(end);
        }
    }
}
