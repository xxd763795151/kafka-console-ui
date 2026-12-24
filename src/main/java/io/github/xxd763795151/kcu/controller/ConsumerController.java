package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AddSubscriptionDTO;
import io.github.xxd763795151.kcu.beans.dto.QueryConsumerGroupDTO;
import io.github.xxd763795151.kcu.beans.dto.ResetOffsetDTO;
import io.github.xxd763795151.kcu.service.ConsumerMemberService;
import io.github.xxd763795151.kcu.service.ConsumerOffsetService;
import io.github.xxd763795151.kcu.service.ConsumerService;
import io.github.xxd763795151.kcu.service.TopicConsumerService;
import io.github.xxd763795151.kcu.utils.GroupOffsets;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.FencedInstanceIdException;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.UnknownMemberIdException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-11 11:16:09
 **/
@RestController
@RequestMapping("/consumer")
public class ConsumerController {

    @Autowired
    private ConsumerService consumerService;

    @Autowired
    private ConsumerMemberService memberService;

    @Autowired
    private ConsumerOffsetService offsetService;

    @Autowired
    private TopicConsumerService topicConsumerService;

    @PostMapping("/group/list")
    public Object getGroupList(@RequestBody(required = false) QueryConsumerGroupDTO dto) {
        if (Objects.isNull(dto)) {
            return consumerService.getConsumerGroupList(null, null);
        }
        List<String> groupIdList = StringUtils.isNotBlank(dto.getGroupId()) ? Collections.singletonList(dto.getGroupId()) : Collections.emptyList();

        Set<GroupState> stateSet = new HashSet<>();
        if (!CollectionUtils.isEmpty(dto.getStates())) {
            dto.getStates().stream().forEach(s -> stateSet.add(GroupState.valueOf(s.toUpperCase())));
        }
        return consumerService.getConsumerGroupList(groupIdList, stateSet);
    }

    @ControllerLog("删除消费组")
    @Permission("group:del")
    @DeleteMapping("/group")
    public Object deleteConsumerGroup(@RequestParam("groupId") String groupId) {
        return consumerService.deleteConsumerGroup(groupId);
    }

    @Permission("group:client")
    @GetMapping("/member")
    public Object getConsumerMembers(@RequestParam("groupId") String groupId) {
        return consumerService.getConsumerMembers(groupId);
    }

    @Permission("group:member:remove")
    @ControllerLog("移除消费组成员")
    @DeleteMapping("/members")
    public ResponseData removeMembers(@RequestBody ConsumerMemberService.Removal request) {
        try {
            memberService.remove(request);
            return ResponseData.create().success("Kafka 已确认移除请求");
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed(ex.getMessage());
        } catch (KafkaException ex) {
            // 整组移除时，Admin 将单个成员的错误包装在 KafkaException 中。
            var cause = ex.getCause() instanceof KafkaException nested ? nested : ex;
            if (cause instanceof GroupAuthorizationException) {
                return ResponseData.create().failed("Kafka 拒绝授权，移除成员需要该消费组的 READ 权限");
            }
            String reason = cause instanceof UnknownMemberIdException || cause instanceof FencedInstanceIdException
                    ? "成员已退出或被替换" : KafkaAdminResults.reason(cause);
            String hint = "ALL".equals(request.scope()) ? "移除可能部分生效，" : "";
            return ResponseData.create().failed(reason + "。" + hint + "请核对最新成员列表");
        }
    }

    @Permission("group:consumer-detail")
    @GetMapping("/detail")
    public Object getConsumerDetail(@RequestParam("groupId") String groupId) {
        return consumerService.getConsumerDetail(groupId);
    }

    @Permission("group:consumer-detail:delete")
    @ControllerLog("删除消费组分区已提交位点")
    @DeleteMapping("/offsets")
    public ResponseData deleteOffsets(@RequestBody ConsumerOffsetService.Deletion request) {
        try {
            return ResponseData.create().data(offsetService.deleteOffsets(request)).success();
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed(ex.getMessage());
        } catch (KafkaException ex) {
            return ResponseData.create().failed(GroupOffsets.failure(ex));
        }
    }

    @ControllerLog("新增消费组")
    @Permission("group:add")
    @PostMapping("/subscription")
    public Object addSubscription(@RequestBody AddSubscriptionDTO subscriptionDTO) {
        return consumerService.addSubscription(subscriptionDTO.getGroupId(), subscriptionDTO.getTopic(), subscriptionDTO.getGroupType());
    }

    @ControllerLog("重置消费位点")
    @Permission({"group:consumer-detail:min",
            "group:consumer-detail:last",
            "group:consumer-detail:timestamp",
            "group:consumer-detail:any"})
    @PostMapping("/reset/offset")
    public Object restOffset(@RequestBody ResetOffsetDTO offsetDTO) {
        ResponseData res = ResponseData.create().failed("unknown");
        switch (offsetDTO.getLevel()) {
            case ResetOffsetDTO.Level.TOPIC:
                switch (offsetDTO.getType()) {
                    case ResetOffsetDTO.Type
                            .EARLIEST:
                        res = consumerService.resetOffsetToEndpoint(offsetDTO.getGroupId(), offsetDTO.getTopic(), OffsetSpec.earliest());
                        break;
                    case ResetOffsetDTO.Type.LATEST:
                        res = consumerService.resetOffsetToEndpoint(offsetDTO.getGroupId(), offsetDTO.getTopic(), OffsetSpec.latest());
                        break;
                    case ResetOffsetDTO.Type.TIMESTAMP:
                        res = consumerService.resetOffsetByDate(offsetDTO.getGroupId(), offsetDTO.getTopic(), offsetDTO.getDateStr());
                        break;
                    default:
                        return ResponseData.create().failed("unknown type");
                }
                break;
            case ResetOffsetDTO.Level.PARTITION:
                switch (offsetDTO.getType()) {
                    case ResetOffsetDTO.Type
                            .SPECIAL:
                        res = consumerService.resetPartitionToTargetOffset(offsetDTO.getGroupId(), new TopicPartition(offsetDTO.getTopic(), offsetDTO.getPartition()), offsetDTO.getOffset());
                        break;
                    default:
                        return ResponseData.create().failed("unknown type");
                }
                break;
            default:
                return ResponseData.create().failed("unknown level");
        }

        return res;
    }

    @GetMapping("/group/id/list")
    public Object getGroupIdList() {
        return consumerService.getGroupIdList();
    }

    @GetMapping("/topic/list")
    public Object getSubscribeTopicList(@RequestParam("groupId") String groupId) {
        return consumerService.getSubscribeTopicList(groupId);
    }

    @Permission({"topic:consumer-detail"})
    @GetMapping("/topic/subscribed")
    public Object getTopicSubscribedByGroups(@RequestParam("topic") String topic) {
        return consumerService.getTopicSubscribedByGroups(topic);
    }

    @Permission({"topic:consumer-detail"})
    @GetMapping("/topic/subscribed/detail")
    public Object getTopicConsumerDetail(@RequestParam("topic") String topic,
                                         @RequestParam(value = "refresh", defaultValue = "false") boolean refresh) {
        return topicConsumerService.getTopicConsumerDetail(topic, refresh);
    }

    @Permission("group:offset-partition")
    @GetMapping("/offset/partition")
    public Object getOffsetPartition(@RequestParam("groupId") String groupId) {
        return consumerService.getOffsetPartition(groupId);
    }
}
