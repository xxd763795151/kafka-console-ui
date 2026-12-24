package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ConsoleData;
import io.github.xxd763795151.kcu.beans.ResponseData;
import org.apache.kafka.common.TopicPartition;
import org.springframework.http.ResponseEntity;

import java.util.List;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-24 23:12:43
 **/
public interface OperationService {

    ResponseData electPreferredLeader(String topic, int partition);

    ResponseData configThrottle(List<Integer> brokerList, long size);

    ResponseData removeThrottle(List<Integer> brokerList);

    ResponseData currentReassignments();

    ResponseData cancelReassignment(TopicPartition partition);

    ResponseData proposedAssignments(String topic, List<Integer> brokerList);

    ResponseEntity<byte[]> export() throws Exception;

    ResponseData importData(ConsoleData data) throws Exception;
}
