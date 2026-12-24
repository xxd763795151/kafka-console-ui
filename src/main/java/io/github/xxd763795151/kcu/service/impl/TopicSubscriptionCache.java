package io.github.xxd763795151.kcu.service.impl;

import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.github.xxd763795151.kcu.service.TopicConsumerService.Detail;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

/** 只保留完整扫描发现的组 ID。位点、成员和积压仅在本次并发请求之间共享。 */
final class TopicSubscriptionCache {
    static final long TTL_SECONDS = 120;
    static final long EMPTY_TTL_SECONDS = 10;

    record Key(ConsumerQueryScope scope, String topic) {}
    private record Entry(List<String> ids, long expiresAt) {}

    record Result(List<String> ids, Detail detail, String warning, String error) {
        static Result failed(String error) {
            return new Result(List.of(), null, null, error);
        }
    }

    static final class Load {
        private final Key key;
        private final Entry cached;
        private final CompletableFuture<Result> future = new CompletableFuture<>();
        private boolean details;

        private Load(Key key, Entry cached, boolean details) {
            this.key = key;
            this.cached = cached;
            this.details = details;
        }

        List<String> candidates() {
            return cached == null ? null : cached.ids();
        }
    }

    private final Ticker clock;
    private final ConsumerQuerySlots slots;
    private final Cache<Key, Entry> entries;
    private final Map<Key, Load> inFlight = new HashMap<>();

    TopicSubscriptionCache(Ticker clock, ConsumerQuerySlots slots) {
        this.clock = clock;
        this.slots = slots;
        entries = CacheBuilder.newBuilder().ticker(clock).maximumSize(512)
                .expireAfterWrite(TTL_SECONDS, SECONDS).build();
    }

    Result query(Key key, boolean refresh, boolean details, long deadline, Function<Load, Result> loader) {
        Load load;
        Semaphore permit = null;
        // 只在选择执行者和发布结果时加锁。等待响应和访问 Kafka 均在锁外。
        synchronized (this) {
            load = inFlight.get(key);
            if (load != null && (!refresh || load.cached == null)) {
                load.details |= details;
            } else {
                var cached = refresh ? null : entries.getIfPresent(key);
                if (cached != null && cached.expiresAt() - clock.read() <= 0) {
                    entries.invalidate(key);
                    cached = null;
                }
                if (!details && cached != null) {
                    return new Result(cached.ids(), null, null, null);
                }
                permit = slots.tryAcquire(key.scope().connection().clusterId());
                if (permit == null) {
                    return Result.failed("当前集群的消费状态查询繁忙，请稍后重试");
                }
                // 仅刷新候选组的请求不能替代显式全量重扫。重扫开始后旧请求失去写缓存的资格。
                load = new Load(key, cached, details);
                inFlight.put(key, load);
            }
        }
        if (permit == null) {
            return await(load, deadline);
        }
        try {
            var result = loader.apply(load);
            if (!load.future.isDone()) {
                finish(load, result, deadline);
            }
            return result;
        } catch (RuntimeException | Error e) {
            synchronized (this) {
                if (inFlight.remove(key, load)) {
                    entries.invalidate(key);
                }
            }
            load.future.completeExceptionally(e);
            throw e;
        } finally {
            permit.release();
        }
    }

    private Result await(Load load, long deadline) {
        try {
            return load.future.get(Math.max(0L, deadline - clock.read()), NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new CompletionException(e);
        }
    }

    // 只查组 ID 时省去成员、末端位点请求。若扫描途中有详情请求加入，继续用同一批位点计算积压。
    synchronized boolean finishIfIdsOnly(Load load, Result ids, long deadline) {
        if (load.details) {
            return false;
        }
        finish(load, ids, deadline);
        return true;
    }

    private synchronized void finish(Load load, Result result, long deadline) {
        if (inFlight.remove(load.key, load)) {
            long now = clock.read();
            if (result.error() != null || result.warning() != null || deadline - now <= 0) {
                entries.invalidate(load.key);
            } else if (load.cached == null) {
                long ttl = result.ids().isEmpty() ? EMPTY_TTL_SECONDS : TTL_SECONDS;
                entries.put(load.key, new Entry(result.ids(), now + SECONDS.toNanos(ttl)));
            } else if (!load.cached.ids().equals(result.ids())) {
                // 候选组消失不等于全量扫描无匹配。缩小候选范围时也不延长上次全量扫描的有效期。
                if (result.ids().isEmpty()) {
                    entries.invalidate(load.key);
                } else {
                    entries.put(load.key, new Entry(result.ids(), load.cached.expiresAt()));
                }
            }
        }
        load.future.complete(result);
    }
}
