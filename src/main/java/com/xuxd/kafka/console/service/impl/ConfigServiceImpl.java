package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.enums.AlterType;
import com.xuxd.kafka.console.beans.vo.ConfigEntryVO;
import com.xuxd.kafka.console.service.ConfigService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import kafka.console.ConfigConsole;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.errors.InvalidConfigurationException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.springframework.stereotype.Service;
import scala.Tuple2;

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
        try {
            var entries = configConsole.getTopicConfig(topic).stream().map(ConfigEntryVO::from).sorted().toList();
            return ResponseData.create().data(entries).success();
        } catch (KafkaException e) {
            return configFailure(e);
        }
    }

    @Override public ResponseData getBrokerConfig(String brokerId) {
        List<ConfigEntry> configEntries = configConsole.getBrokerConfig(brokerId);
        List<ConfigEntryVO> vos = configEntries.stream().map(ConfigEntryVO::from).sorted().collect(Collectors.toList());
        return ResponseData.create().data(vos).success();
    }

    @Override public ResponseData getBrokerLoggerConfig(String brokerId) {
        List<ConfigEntry> configEntries = configConsole.getBrokerLoggerConfig(brokerId);
        List<ConfigEntryVO> vos = configEntries.stream().map(ConfigEntryVO::from).sorted().collect(Collectors.toList());
        return ResponseData.create().data(vos).success();
    }

    @Override public ResponseData alterBrokerConfig(String brokerId, ConfigEntry entry, AlterType type) {
        Tuple2<Object, String> tuple2 = null;
        switch (type) {
            case SET:
                tuple2 = configConsole.setBrokerConfig(brokerId, entry);
                break;
            case DELETE:
                tuple2 = configConsole.deleteBrokerConfig(brokerId, entry);
                break;
        }
        return (boolean) tuple2._1() ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override public ResponseData alterBrokerLoggerConfig(String brokerId, ConfigEntry entry, AlterType type) {
        Tuple2<Object, String> tuple2 = null;
        switch (type) {
            case SET:
                tuple2 = configConsole.setBrokerLoggerConfig(brokerId, entry);
                break;
            case DELETE:
                tuple2 = configConsole.deleteBrokerLoggerConfig(brokerId, entry);
                break;
        }
        return (boolean) tuple2._1() ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override
    public ResponseData alterTopicConfig(String topic, ConfigEntry entry, AlterType type) {
        AlterConfigOp change = switch (type) {
            case SET -> new AlterConfigOp(entry, AlterConfigOp.OpType.SET);
            case DELETE -> new AlterConfigOp(new ConfigEntry(entry.name(), null), AlterConfigOp.OpType.DELETE);
        };
        return applyTopicChanges(topic, List.of(change));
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
        try {
            configConsole.alterTopicConfigs(topic, changes);
            return ResponseData.create().success();
        } catch (KafkaException e) {
            return configFailure(e);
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

    private ResponseData configFailure(KafkaException e) {
        // AuthenticationException and AuthorizationException also extend InvalidConfigurationException.
        if (e.getClass() == InvalidConfigurationException.class) {
            return ResponseData.create().failed("Kafka 拒绝了配置变更。" + e.getMessage());
        }
        if (e instanceof UnknownTopicOrPartitionException) {
            return ResponseData.create().failed("Topic 不存在或已删除");
        }
        return ResponseData.create().failed(KafkaAdminResults.reason(e));
    }

}
