package io.github.xxd763795151.kcu.beans;

import io.github.xxd763795151.kcu.beans.vo.ConsumerRecordVO;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 时间和最近 N 条查询共享一次扫描的计数、摘要预算和截断原因。
 */
public class MessageSearchResult {

    public static final String REASON_SCAN_LIMIT = "SCAN_LIMIT";
    public static final String REASON_RETURN_LIMIT = "RETURN_LIMIT";
    public static final String REASON_BYTE_LIMIT = "BYTE_LIMIT";
    public static final String REASON_TIMEOUT = "TIMEOUT";
    public static final String REASON_PARTIAL_PARTITION_FAILURE = "PARTIAL_PARTITION_FAILURE";
    public static final String REASON_POLL_ERROR = "POLL_ERROR";
    public static final String REASON_REGEX_INPUT_LIMIT = "REGEX_INPUT_LIMIT";
    public static final String REASON_LOOKBACK_LIMIT = "LOOKBACK_LIMIT";

    private final List<PartitionWindow> windows = new ArrayList<>();
    private int regexSkipped;

    private List<ConsumerRecordVO> records = new ArrayList<>();

    private int searchNum;

    private long resultBytes;

    private Set<String> truncationReasons = new LinkedHashSet<>();

    private List<FailedPartition> failedPartitions = new ArrayList<>();

    private String errorMessage;

    private boolean failed;

    public record PartitionWindow(int partition, int visible, String status) {}

    public List<PartitionWindow> getWindows() {
        return windows;
    }

    public void sortLatest() {
        records.sort(Comparator.comparingInt(ConsumerRecordVO::getPartition)
                .thenComparing(Comparator.comparingLong(ConsumerRecordVO::getOffset).reversed()));
    }

    public int getRegexSkipped() {
        return regexSkipped;
    }

    public void skipRegexInput() {
        regexSkipped++;
        addTruncationReason(REASON_REGEX_INPUT_LIMIT);
    }

    public boolean reachedLimit(MessageSearchLimits limits) {
        if (searchNum >= limits.scanLimit()) {
            addTruncationReason(REASON_SCAN_LIMIT);
            return true;
        }
        if (records.size() >= limits.returnLimit()) {
            addTruncationReason(REASON_RETURN_LIMIT);
            return true;
        }
        return false;
    }

    /** 调用方在每次扫描前检查条数及截止时间。摘要超出字节预算时立即停止。 */
    public boolean scan(ConsumerRecord<byte[], byte[]> record, long endTime, MessageFilter filter,
                        MessageSearchLimits limits) {
        searchNum++;
        if (record.timestamp() > endTime || (filter != null && !filter.matches(record, this))) {
            return true;
        }
        var summary = ConsumerRecordVO.fromConsumerRecord(record, limits.keyPreviewMaxBytes());
        long bytes = summary.estimatedSummaryBytes();
        if (resultBytes + bytes > limits.maxListBytes()) {
            addTruncationReason(REASON_BYTE_LIMIT);
            return false;
        }
        records.add(summary);
        resultBytes += bytes;
        return true;
    }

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
                case REASON_REGEX_INPUT_LIMIT -> parts.add(regexSkipped + " 条消息的正文超过 "
                        + formatBytes(MessageSearchLimits.MAX_REGEX_INPUT_BYTES) + "，已计入扫描量，未执行正则匹配");
                case REASON_LOOKBACK_LIMIT -> parts.add("部分分区已达到回溯上限（每分区最多 "
                        + MessageSearchLimits.MAX_LOOKBACK_OFFSETS + " 个位点、"
                        + MessageSearchLimits.MAX_LOOKBACK_SEGMENTS + " 段），更早位置可能仍有可见消息");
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
        return bytes % 1024 == 0 ? bytes / 1024 + " KiB" : bytes + " B";
    }

    public record FailedPartition(int partition, String reason) {
    }
}
