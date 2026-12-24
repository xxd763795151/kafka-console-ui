package io.github.xxd763795151.kcu.beans.vo;

import java.util.List;
import lombok.Data;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartitionInfo;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-23 15:15:29
 **/
@Data
public class TopicPartitionVO {

    private int partition;

    private String leader;

    private List<String> replicas;

    private List<String> isr;

    private List<String> elr;

    private List<String> lastKnownElr;

    private Long beginOffset;

    private Long endOffset;

    private Long diff;

    private long beginTime = -1L;

    private long endTime = -1L;

    public static TopicPartitionVO from(TopicPartitionInfo partitionInfo) {
        TopicPartitionVO partitionVO = new TopicPartitionVO();
        partitionVO.setPartition(partitionInfo.partition());
        Node leader = partitionInfo.leader();
        partitionVO.setLeader(leader == null || leader.isEmpty() ? null : leader.toString());
        partitionVO.setReplicas(partitionInfo.replicas().stream().map(node -> node.isEmpty()
            ? "Broker " + node.idString()
            : node.host() + ":" + node.port() + " (id: " + node.idString() + ")").toList());
        partitionVO.setIsr(brokerIds(partitionInfo.isr()));
        partitionVO.setElr(brokerIds(partitionInfo.elr()));
        partitionVO.setLastKnownElr(brokerIds(partitionInfo.lastKnownElr()));
        return partitionVO;
    }

    private static List<String> brokerIds(List<Node> nodes) {
        // The Metadata fallback omits ELR fields. An empty list is a reported value.
        return nodes == null ? null : nodes.stream().map(Node::idString).toList();
    }
}
