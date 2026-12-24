package io.github.xxd763795151.kcu.beans;

import io.github.xxd763795151.kcu.config.ContextConfig;

/**
 * 后端强制执行的消息检索资源与耗时上限。
 */
public record MessageSearchLimits(
        int scanLimit,
        int returnLimit,
        long timeoutMs,
        int keyPreviewMaxBytes,
        long maxListBytes
) {
    public static final int DEFAULT_SCAN_LIMIT = 5_000;
    public static final int MAX_SCAN_LIMIT = 100_000;
    public static final int MAX_RETURN_LIMIT = 5_000;
    public static final long MAX_QUERY_TIMEOUT_MS = 15_000L;
    public static final int KEY_PREVIEW_MAX_BYTES = 256;
    public static final int MAX_REGEX_LENGTH = 256;
    public static final int MAX_REGEX_INPUT_BYTES = 64 * 1024;
    public static final int DEFAULT_LATEST_COUNT = 50;
    public static final int MAX_LATEST_COUNT = 1_000;
    public static final int MAX_LOOKBACK_OFFSETS = 10_000;
    public static final int MAX_LOOKBACK_SEGMENTS = 32;
    // 独立于条数限制的列表累计摘要字节上限（默认 1 MiB，可通过实测压测校准）。
    public static final long DEFAULT_MAX_LIST_BYTES = 1024L * 1024L;

    public MessageSearchLimits {
        if (scanLimit <= 0) {
            throw new IllegalArgumentException("scanLimit must be positive");
        }
        if (returnLimit <= 0) {
            throw new IllegalArgumentException("returnLimit must be positive");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("timeoutMs must be positive");
        }
        if (keyPreviewMaxBytes < 0) {
            throw new IllegalArgumentException("keyPreviewMaxBytes must not be negative");
        }
        if (maxListBytes <= 0) {
            throw new IllegalArgumentException("maxListBytes must be positive");
        }
    }

    public static MessageSearchLimits forRequest(int requestedFilterNumber, int connectionTimeoutMs) {
        int scan = requestedFilterNumber <= 0
                ? DEFAULT_SCAN_LIMIT
                : Math.min(requestedFilterNumber, MAX_SCAN_LIMIT);
        int ret = Math.min(scan, MAX_RETURN_LIMIT);
        long timeout = effectiveTimeoutMs(connectionTimeoutMs);
        return new MessageSearchLimits(scan, ret, timeout, KEY_PREVIEW_MAX_BYTES, DEFAULT_MAX_LIST_BYTES);
    }

    public static long effectiveTimeoutMs(int connectionTimeoutMs) {
        return connectionTimeoutMs <= 0
                ? ContextConfig.DEFAULT_REQUEST_TIMEOUT_MS
                : Math.min(connectionTimeoutMs, MAX_QUERY_TIMEOUT_MS);
    }
}
