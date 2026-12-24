package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.enums.AlterType;
import io.github.xxd763795151.kcu.beans.vo.ConfigEntryVO;
import io.github.xxd763795151.kcu.service.ConfigService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import java.util.ArrayList;
import java.util.List;
import io.github.xxd763795151.kcu.client.ConfigConsole;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.config.ConfigResource.Type;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.InvalidConfigurationException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.springframework.stereotype.Service;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-11-02 19:57:57
 **/
@Service
public class ConfigServiceImpl implements ConfigService {

    private final ConfigConsole configConsole;

    public ConfigServiceImpl(ConfigConsole configConsole) {
        this.configConsole = configConsole;
    }

    @Override public ResponseData getTopicConfig(String topic) {
        return getConfig(Type.TOPIC, topic);
    }

    @Override public ResponseData getBrokerConfig(String brokerId) {
        return getConfig(Type.BROKER, brokerId);
    }

    @Override public ResponseData getBrokerLoggerConfig(String brokerId) {
        return getConfig(Type.BROKER_LOGGER, brokerId);
    }

    private ResponseData getConfig(Type type, String name) {
        try {
            var entries = configConsole.getConfig(type, name).stream().map(ConfigEntryVO::from).sorted().toList();
            return ResponseData.create().data(entries).success();
        } catch (KafkaException ex) {
            return configFailure(type, ex);
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed("配置资源名称或 Broker ID 无效");
        }
    }

    @Override public ResponseData alterBrokerConfig(String brokerId, ConfigEntry entry, AlterType type) {
        return applyChanges(Type.BROKER, brokerId, List.of(change(entry, type)));
    }

    @Override public ResponseData alterBrokerLoggerConfig(String brokerId, ConfigEntry entry, AlterType type) {
        return applyChanges(Type.BROKER_LOGGER, brokerId, List.of(change(entry, type)));
    }

    @Override
    public ResponseData alterTopicConfig(String topic, ConfigEntry entry, AlterType type) {
        return applyTopicChanges(topic, List.of(change(entry, type)));
    }

    private static AlterConfigOp change(ConfigEntry entry, AlterType type) {
        return switch (type) {
            case SET -> new AlterConfigOp(entry, AlterConfigOp.OpType.SET);
            case DELETE -> new AlterConfigOp(new ConfigEntry(entry.name(), null), AlterConfigOp.OpType.DELETE);
        };
    }

    @Override
    public ResponseData setRemoteCopyLag(String topic, String lagMs, String lagBytes) {
        if (lagMs == null && lagBytes == null) {
            return ResponseData.create().failed("请至少修改一项上传延迟");
        }
        // Send one resource update, leaving unchanged values and their sources intact.
        List<AlterConfigOp> changes = new ArrayList<>(2);
        if (lagMs != null) {
            var entry = new ConfigEntry(TopicConfig.REMOTE_COPY_LAG_MS_CONFIG, lagMs);
            changes.add(new AlterConfigOp(entry, AlterConfigOp.OpType.SET));
        }
        if (lagBytes != null) {
            var entry = new ConfigEntry(TopicConfig.REMOTE_COPY_LAG_BYTES_CONFIG, lagBytes);
            changes.add(new AlterConfigOp(entry, AlterConfigOp.OpType.SET));
        }
        return applyTopicChanges(topic, changes);
    }

    private ResponseData applyTopicChanges(String topic, List<AlterConfigOp> changes) {
        if (topic == null || topic.isBlank()) {
            return ResponseData.create().failed("请选择 Topic");
        }
        for (var change : changes) {
            if (change.opType() == AlterConfigOp.OpType.SET && !validCopyLag(change.configEntry())) {
                return ResponseData.create().failed(change.configEntry().name() + " 必须是 -1 到 " + Long.MAX_VALUE + " 之间的整数");
            }
        }
        return applyChanges(Type.TOPIC, topic, changes);
    }

    private ResponseData applyChanges(Type type, String name, List<AlterConfigOp> changes) {
        try {
            configConsole.alterConfigs(type, name, changes);
            return ResponseData.create().success();
        } catch (KafkaException e) {
            return configFailure(type, e);
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed("配置资源名称或 Broker ID 无效");
        }
    }

    private boolean validCopyLag(ConfigEntry entry) {
        if (!TopicConfig.REMOTE_COPY_LAG_MS_CONFIG.equals(entry.name()) &&
                !TopicConfig.REMOTE_COPY_LAG_BYTES_CONFIG.equals(entry.name())) {
            return true;
        }
        try {
            return Long.parseLong(entry.value()) >= -1;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private ResponseData configFailure(Type type, KafkaException e) {
        // AuthenticationException and AuthorizationException also extend InvalidConfigurationException.
        if (type == Type.TOPIC && e.getClass() == InvalidConfigurationException.class) {
            return ResponseData.create().failed("Kafka 拒绝了配置变更。" + e.getMessage());
        }
        if (e instanceof UnknownTopicOrPartitionException) {
            return ResponseData.create().failed("Topic 不存在或已删除");
        }
        return ResponseData.create().failed(KafkaAdminResults.reason(e));
    }

}
