package io.github.xxd763795151.kcu.utils;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.*;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

public final class KafkaAdminResults {
    private KafkaAdminResults() {}

    private static final class MissingResultException extends KafkaException {}

    public static <T> T await(KafkaFuture<T> future) {
        return await(future, null);
    }

    public static <T> T await(KafkaFuture<T> future, Integer timeoutMs) {
        try {
            return timeoutMs == null ? future.get() : future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException ex) {
            throw new TimeoutException("Kafka request timed out", ex);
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

    public static <K> KafkaOperationResult batch(Collection<K> targets, Function<K, KafkaFuture<?>> lookup, int timeoutMs) {
        var failures = failures(targets, lookup, timeoutMs);
        if (failures.isEmpty()) {
            return KafkaOperationResult.ok();
        }
        var reasons = new LinkedHashMap<K, String>();
        failures.forEach((key, error) -> reasons.put(key, reason(error)));
        return KafkaOperationResult.failed("未成功或未确认的目标 " + reasons);
    }

    // 所有 future 来自同一批请求。即使第一项耗尽预算，也要收取其他已经完成的结果。
    public static <K> Map<K, Throwable> failures(Collection<K> targets, Function<K, KafkaFuture<?>> lookup, int timeoutMs) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        Map<K, Throwable> failures = new LinkedHashMap<>();
        for (K target : targets) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptException("Interrupted while waiting for Kafka");
            }
            try {
                var future = lookup.apply(target);
                if (future == null) {
                    failures.put(target, new MissingResultException());
                    continue;
                }
                future.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (ExecutionException ex) {
                failures.put(target, ex.getCause());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new InterruptException(ex);
            } catch (java.util.concurrent.TimeoutException ex) {
                failures.put(target, new TimeoutException(ex));
            } catch (RuntimeException ex) {
                failures.put(target, ex);
            }
        }
        return failures;
    }

    public static String reason(Throwable error) {
        if (error instanceof MissingResultException) {
            return "未返回结果";
        }
        if (error instanceof InterruptException || error.getCause() instanceof InterruptedException) {
            return "操作已中断";
        }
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
