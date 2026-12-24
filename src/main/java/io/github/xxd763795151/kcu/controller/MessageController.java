package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.ForwardMessage;
import io.github.xxd763795151.kcu.beans.QueryMessage;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.SendMessage;
import io.github.xxd763795151.kcu.beans.dto.QueryMessageDTO;
import io.github.xxd763795151.kcu.beans.dto.QuerySendStatisticsDTO;
import io.github.xxd763795151.kcu.service.MessageConsumerService;
import io.github.xxd763795151.kcu.service.MessageService;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:22:19
 **/
@RestController
@RequestMapping("/message")
public class MessageController {

    @Autowired
    private MessageService messageService;

    @Autowired
    private MessageConsumerService messageConsumers;

    @Permission("message:search-time")
    @PostMapping("/search/time")
    public Object searchByTime(@RequestBody QueryMessageDTO dto) {
        return messageService.searchByTime(dto.toQueryMessage());
    }

    @Permission("message:search-offset")
    @PostMapping("/search/offset")
    public Object searchByOffset(@RequestBody QueryMessageDTO dto) {
        return messageService.searchByOffset(dto.toQueryMessage());
    }

    @Permission("message:detail")
    @PostMapping("/search/detail")
    public Object searchDetail(@RequestBody QueryMessageDTO dto) {
        return messageService.searchDetail(dto.toQueryMessage());
    }

    @Permission("message:detail")
    @PostMapping("/search/consumers")
    public Object consumers(@RequestBody MessageConsumerService.Query query) {
        return messageConsumers.query(query);
    }

    @GetMapping("/deserializer/list")
    public Object deserializerList() {
        return messageService.deserializerList();
    }

    @PostMapping("/send")
    @ControllerLog("在线发送消息")
    @Permission("message:send")
    public Object send(@RequestBody SendMessage message) {
        return messageService.sendWithHeader(message);
    }

    @ControllerLog("重新发送消息")
    @Permission("message:resend")
    @PostMapping("/resend")
    public Object resend(@RequestBody SendMessage message) {
        return messageService.resend(message);
    }

    @ControllerLog("在线删除消息")
    @Permission("message:del")
    @DeleteMapping
    public Object delete(@RequestBody List<QueryMessage> messages) {
        if (CollectionUtils.isEmpty(messages)) {
            return ResponseData.create().failed("params is null");
        }
        return messageService.delete(messages);
    }

    @Permission("message:send-statistics")
    @PostMapping("/send/statistics")
    public Object sendStatistics(@RequestBody QuerySendStatisticsDTO dto) {
        if (StringUtils.isEmpty(dto.getTopic())) {
            return ResponseData.create().failed("Topic is null");
        }
        return messageService.sendStatisticsByTime(dto);
    }

    @Permission("message:forward")
    @ControllerLog("消息转发")
    @PostMapping("/forward")
    public Object forward(@RequestBody ForwardMessage message) {
        return messageService.forward(message);
    }
}
