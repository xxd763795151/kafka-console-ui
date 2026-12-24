package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.enums.AlterType;
import org.apache.kafka.clients.admin.ConfigEntry;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-11-02 19:57:43
 **/
public interface ConfigService {

    ResponseData getTopicConfig(String topic);

    ResponseData getBrokerConfig(String brokerId);

    ResponseData getBrokerLoggerConfig(String brokerId);

    ResponseData alterBrokerConfig(String brokerId, ConfigEntry entry, AlterType type);

    ResponseData alterBrokerLoggerConfig(String brokerId, ConfigEntry entry, AlterType type);

    ResponseData alterTopicConfig(String topic, ConfigEntry entry, AlterType type);

    ResponseData setRemoteCopyLag(String topic, String lagMs, String lagBytes);
}
