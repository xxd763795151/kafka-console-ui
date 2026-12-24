package io.github.xxd763795151.kcu.beans.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import lombok.Data;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.common.config.TopicConfig;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-11-03 15:32:08
 **/
@Data
public class ConfigEntryVO implements Comparable {

    private static final Map<String, Integer> ORDER_DICTIONARY = new HashMap<>();

    static {
        ORDER_DICTIONARY.put("DYNAMIC_TOPIC_CONFIG", 0);
        ORDER_DICTIONARY.put("DYNAMIC_BROKER_LOGGER_CONFIG", 1);
        ORDER_DICTIONARY.put("DYNAMIC_BROKER_CONFIG", 2);
        ORDER_DICTIONARY.put("DYNAMIC_DEFAULT_BROKER_CONFIG", 3);
        ORDER_DICTIONARY.put("DEFAULT_CONFIG", 4);
        ORDER_DICTIONARY.put("STATIC_BROKER_CONFIG", 5);
        ORDER_DICTIONARY.put("UNKNOWN", 6);
    }

    private String name;

    private String value;

    private String source;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String inheritedValue;

    private boolean sensitive;

    private boolean readOnly;

    public static ConfigEntryVO from(ConfigEntry entry) {
        ConfigEntryVO vo = new ConfigEntryVO();
        vo.name = entry.name();
        vo.value = entry.value();
        vo.source = entry.source().name();
        vo.sensitive = entry.isSensitive();
        vo.readOnly = entry.isReadOnly();
        boolean copyLag = TopicConfig.REMOTE_COPY_LAG_MS_CONFIG.equals(vo.name)
                || TopicConfig.REMOTE_COPY_LAG_BYTES_CONFIG.equals(vo.name);
        if (copyLag && !vo.sensitive && entry.source() == ConfigEntry.ConfigSource.DYNAMIC_TOPIC_CONFIG) {
            // Kafka returns synonyms in precedence order, starting with the Topic override.
            vo.inheritedValue = entry.synonyms().stream()
                    .filter(s -> s.source() != ConfigEntry.ConfigSource.DYNAMIC_TOPIC_CONFIG)
                    .map(ConfigEntry.ConfigSynonym::value).filter(Objects::nonNull).findFirst().orElse(null);
        }
        return vo;
    }

    @Override public int compareTo(Object o) {

        ConfigEntryVO that = (ConfigEntryVO) o;

        if (this.readOnly != that.readOnly) {
            return this.readOnly ? 1 : -1;
        }

        if (!this.source.equals(that.source)) {
            return ORDER_DICTIONARY.get(this.source) - ORDER_DICTIONARY.get(that.source);
        }

        return this.name.compareTo(that.name);
    }
}
