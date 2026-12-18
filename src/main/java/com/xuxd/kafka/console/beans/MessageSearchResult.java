package com.xuxd.kafka.console.beans;

import com.xuxd.kafka.console.beans.vo.ConsumerRecordVO;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 按时间检索消息的执行结果，包含轻量摘要列表、扫描计数、截断原因与分区失败明细。
 */
public class MessageSearchResult {

    public static final String REASON_SCAN_LIMIT = "SCAN_LIMIT";
    public static final String REASON_RETURN_LIMIT = "RETURN_LIMIT";
    public static final String REASON_BYTE_LIMIT = "BYTE_LIMIT";
    public static final String REASON_TIMEOUT = "TIMEOUT";
    public static final String REASON_PARTIAL_PARTITION_FAILURE = "PARTIAL_PARTITION_FAILURE";
    public static final String REASON_POLL_ERROR = "POLL_ERROR";

    private List<ConsumerRecordVO> records = new ArrayList<>();

    private int searchNum;

    private long resultBytes;

    private Set<String> truncationReasons = new LinkedHashSet<>();

    private List<FailedPartition> failedPartitions = new ArrayList<>();

    private String errorMessage;

    private boolean failed;

    public List<ConsumerRecordVO> getRecords() {
        return records;
    }

    public void setRecords(List<ConsumerRecordVO> records) {
        this.records = records;
    }

    public int getSearchNum() {
        return searchNum;
    }

    public void setSearchNum(int searchNum) {
        this.searchNum = searchNum;
    }

    public long getResultBytes() {
        return resultBytes;
    }

    public void setResultBytes(long resultBytes) {
        this.resultBytes = resultBytes;
    }

    public Set<String> getTruncationReasons() {
        return truncationReasons;
    }

    public void setTruncationReasons(Set<String> truncationReasons) {
        this.truncationReasons = truncationReasons;
    }

    public List<FailedPartition> getFailedPartitions() {
        return failedPartitions;
    }

    public void setFailedPartitions(List<FailedPartition> failedPartitions) {
        this.failedPartitions = failedPartitions;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public boolean isFailed() {
        return failed;
    }

    public void setFailed(boolean failed) {
        this.failed = failed;
    }

    public void addTruncationReason(String reason) {
        if (reason != null && !reason.isBlank()) {
            truncationReasons.add(reason);
        }
    }

    public boolean isTruncated() {
        return !truncationReasons.isEmpty();
    }

    public String primaryTruncationReason() {
        return truncationReasons.isEmpty() ? null : truncationReasons.iterator().next();
    }

    public String buildTruncationMessage(MessageSearchLimits limits) {
        if (!isTruncated()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (String reason : truncationReasons) {
            switch (reason) {
                case REASON_SCAN_LIMIT -> parts.add("已达到单次最大扫描条数限制（" + limits.scanLimit() + " 条），剩余消息未继续扫描");
                case REASON_RETURN_LIMIT -> parts.add("已达到单次最大返回条数限制（" + limits.returnLimit() + " 条），剩余消息未继续扫描");
                case REASON_BYTE_LIMIT -> parts.add("已达到单次列表累计字节数限制（" + formatBytes(limits.maxListBytes()) + "），剩余消息未继续收集");
                case REASON_TIMEOUT -> parts.add("已达到单次查询总耗时限制（" + limits.timeoutMs() + " ms），仅返回超时前已扫描到的部分结果");
                case REASON_PARTIAL_PARTITION_FAILURE -> {
                    String pids = failedPartitions.stream()
                            .map(fp -> String.valueOf(fp.partition()))
                            .collect(Collectors.joining("、"));
                    parts.add("部分分区查询失败（分区 " + pids + "），仅返回其余可用分区的结果");
                }
                case REASON_POLL_ERROR -> parts.add(errorMessage != null && !errorMessage.isBlank()
                        ? "拉取中途异常（" + errorMessage + "），仅返回异常前已收集的部分结果"
                        : "拉取中途发生异常，仅返回异常前已收集的部分结果");
                default -> parts.add("结果已截断（" + reason + "）");
            }
        }
        return String.join("；", parts);
    }

    private static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L && bytes % (1024L * 1024L) == 0) {
            return (bytes / (1024L * 1024L)) + " MiB";
        }
        if (bytes >= 1024L && bytes % 1024L == 0) {
            return (bytes / 1024L) + " KiB";
        }
        return bytes + " B";
    }

    public record FailedPartition(int partition, String reason) {
    }
}
