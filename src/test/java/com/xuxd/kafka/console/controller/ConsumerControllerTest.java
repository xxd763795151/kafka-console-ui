package com.xuxd.kafka.console.controller;

import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.service.ConsumerMemberService;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.UnknownMemberIdException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class ConsumerControllerTest {
    @Mock private ConsumerMemberService service;
    @InjectMocks private ConsumerController controller;

    private final ConsumerMemberService.Removal request = new ConsumerMemberService.Removal(
            "1", "orders", "Classic", "ALL",
            List.of(new ConsumerMemberService.Identity("member", null, "client", "/host", null)), "orders");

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
