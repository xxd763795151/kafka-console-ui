package com.xuxd.kafka.console.utils;

import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.*;

import java.util.concurrent.ExecutionException;

public final class KafkaAdminResults {
    private KafkaAdminResults() {}

    public static <T> T await(KafkaFuture<T> future) {
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KafkaException("Interrupted", ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof KafkaException kafka) {
                throw kafka;
            }
            throw new KafkaException(ex.getCause());
        }
    }

    public static String reason(Throwable error) {
        if (error instanceof AuthorizationException) {
            return "Kafka 拒绝授权";
        }
        if (error instanceof AuthenticationException) {
            return "Kafka 认证失败";
        }
        if (error instanceof UnsupportedVersionException) {
            return "当前集群不支持此 API 或未启用对应特性";
        }
        if (error instanceof GroupIdNotFoundException) {
            return "组不存在或已删除";
        }
        if (error instanceof UnknownTopicOrPartitionException) {
            return "Topic 或分区不存在";
        }
        if (error instanceof TimeoutException) {
            return "Kafka 请求超时";
        }
        return "Kafka 查询失败（" + error.getClass().getSimpleName() + "）";
    }
}
