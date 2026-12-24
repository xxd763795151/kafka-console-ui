package io.github.xxd763795151.kcu.service.impl;

import com.google.common.collect.MapMaker;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Semaphore;

/**
 * 限制同一管理台实例对单个集群连接并发执行消费组扫描与位点查询的请求数，供 D1 和 D2 共用。
 */
@Component
class ConsumerQuerySlots {
    private final int permits;
    private final ConcurrentMap<Long, Semaphore> slots = new MapMaker().weakValues().makeMap();

    ConsumerQuerySlots() {
        this(ConsumerBatchQueries.MAX_CONCURRENT);
    }

    ConsumerQuerySlots(int permits) {
        this.permits = permits;
    }

    Semaphore tryAcquire(Long clusterInfoId) {
        long key = clusterInfoId == null ? -1L : clusterInfoId;
        var semaphore = slots.computeIfAbsent(key, id -> new Semaphore(permits));
        return semaphore.tryAcquire() ? semaphore : null;
    }
}
