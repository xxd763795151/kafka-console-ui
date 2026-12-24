package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.service.ConsumerMemberService;
import io.github.xxd763795151.kcu.service.ConsumerOffsetService;
import io.github.xxd763795151.kcu.utils.GroupOffsets;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.UnknownMemberIdException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class ConsumerControllerTest {
    @Mock private ConsumerMemberService service;
    @Mock private ConsumerOffsetService offsets;
    @InjectMocks private ConsumerController controller;

    private final ConsumerMemberService.Removal request = new ConsumerMemberService.Removal(
            "1", "orders", "Classic", "ALL",
            List.of(new ConsumerMemberService.Identity("member", null, "client", "/host", null)), "orders");

    @Test void fractionalPartitionIsNeverTruncatedToAnotherPartition() {
        var mapper = JsonMapper.builder().build();
        String body = """
                {"connectionId":"31","groupId":"orders","type":"Classic","confirmation":"orders",
                 "partitions":[{"topic":"input","partition":%s,"offset":"9007199254740993"}]}
                """;
        var valid = mapper.readValue(body.formatted("0"), ConsumerOffsetService.Deletion.class);
        var row = valid.partitions().get(0);
        assertEquals(0, row.partition());
        assertEquals("9007199254740993", row.offset());
        for (String partition : List.of("0.9", "-0.1", "2147483648", "null")) {
            var invalid = mapper.readValue(body.formatted(partition), ConsumerOffsetService.Deletion.class);
            assertThrows(IllegalArgumentException.class, () -> GroupOffsets.parseOffsets(invalid.partitions()));
        }
    }

    @Test void failedPreflightDoesNotReportSuccessfulDeletion() {
        var deletion = new ConsumerOffsetService.Deletion("31", "orders", "Classic", List.of(), "orders");
        doThrow(new IllegalArgumentException("请选择分区")).when(offsets).deleteOffsets(deletion);
        var response = controller.deleteOffsets(deletion);
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertEquals("请选择分区", response.getMsg());
    }

    @Test void groupAuthorizationFailureExplainsReadPermission() {
        doThrow(GroupAuthorizationException.forGroupId("orders")).when(service).remove(request);
        var response = controller.removeMembers(request);
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertTrue(response.getMsg().contains("READ"));
    }

    @Test void wrappedMemberFailureWarnsThatOtherRemovalsMayHaveSucceeded() {
        doThrow(new KafkaException("remove", new UnknownMemberIdException("left"))).when(service).remove(request);
        var response = controller.removeMembers(request);
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertTrue(response.getMsg().contains("成员已退出"));
        assertTrue(response.getMsg().contains("部分生效"));
    }
}
