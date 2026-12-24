package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ConsumerMemberService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.DescribeConsumerGroupsOptions;
import org.apache.kafka.clients.admin.MemberToRemove;
import org.apache.kafka.clients.admin.RemoveMembersFromConsumerGroupOptions;
import org.apache.kafka.common.GroupType;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

@Service
public class ConsumerMemberServiceImpl extends KafkaConsole implements ConsumerMemberService {
    public ConsumerMemberServiceImpl(KafkaConfig config) {
        super(config);
    }

    @Override
    public void remove(Removal request) {
        if (request == null || request.groupId() == null || request.groupId().isBlank()
                || !("Classic".equals(request.type()) || "Consumer".equals(request.type()))) {
            throw new IllegalArgumentException("请选择 Classic 或 Consumer 消费组");
        }
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        if (connection == null || !connection.toString().equals(request.connectionId())) {
            throw new IllegalArgumentException("当前集群连接已变化，请重新打开成员列表");
        }
        var members = request.members();
        if (members == null || members.isEmpty() || members.stream().anyMatch(m ->
                m == null || m.memberId() == null || m.memberId().isBlank())
                || members.stream().map(Identity::memberId).distinct().count() != members.size()) {
            throw new IllegalArgumentException("成员信息缺失或重复，请刷新成员列表");
        }

        // Kafka 的无参选项会重新查询并移除全部成员，只有明确选择 ALL 才能使用。
        boolean all = "ALL".equals(request.scope());
        String instance = members.get(0).instanceId();
        if (!all && (!"STATIC".equals(request.scope()) || members.size() != 1
                || instance == null || instance.isBlank())) {
            throw new IllegalArgumentException("单独移除需要指定一个静态成员的实例 ID");
        }
        if (!(all ? request.groupId() : instance).equals(request.confirmation())) {
            throw new IllegalArgumentException("确认文字不匹配");
        }

        withAdminClient(admin -> {
            var id = request.groupId();
            var group = await(admin.describeConsumerGroups(List.of(id), withTimeoutMs(new DescribeConsumerGroupsOptions()))
                    .describedGroups().get(id));
            if (group.isSimpleConsumerGroup() || group.type() != GroupType.parse(request.type())) {
                throw new IllegalArgumentException("消费组类型已变化或不支持移除成员，请刷新组列表");
            }
            var current = group.members().stream().map(m -> new Identity(m.consumerId(),
                    m.groupInstanceId().orElse(null), m.clientId(), m.host(), m.memberEpoch().orElse(null)))
                    .collect(Collectors.toSet());
            if (all ? !current.equals(Set.copyOf(members)) : !current.contains(members.get(0))) {
                throw new IllegalArgumentException("成员已退出或身份发生变化，请核对最新成员列表");
            }
            var options = all ? new RemoveMembersFromConsumerGroupOptions()
                    : new RemoveMembersFromConsumerGroupOptions(List.of(new MemberToRemove(instance)));
            return await(admin.removeMembersFromConsumerGroup(id, withTimeoutMs(options)).all());
        });
    }
}
