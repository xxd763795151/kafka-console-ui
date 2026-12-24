package io.github.xxd763795151.kcu.utils;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-08 16:21:43
 **/
public class ConvertUtil {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .changeDefaultPropertyInclusion(value -> value.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();
    private static final TypeReference<Map<String, String>> PROPERTY_MAP = new TypeReference<>() {};

    public static String toJsonString(Object src) {
        return JSON.writeValueAsString(src);
    }

    public static Properties toProperties(String jsonStr) {
        Properties properties = new Properties();
        properties.putAll(readProperties(jsonStr));
        return properties;
    }

    public static List<String> jsonStr2List(String jsonStr) {
        return readProperties(jsonStr).entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .toList();
    }

    private static Map<String, String> readProperties(String jsonStr) {
        // 存量连接可能用空串或 JSON null 表示未配置。单个属性值必须能转换为字符串。
        if (jsonStr == null || jsonStr.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> values = JSON.readValue(jsonStr, PROPERTY_MAP);
            if (values == null) {
                return Map.of();
            }
            if (values.containsValue(null)) {
                throw new IllegalArgumentException("集群属性值不能为 null");
            }
            return values;
        } catch (JacksonException e) {
            // 解析异常可能包含连接凭据。
            throw new IllegalArgumentException("集群属性格式错误");
        }
    }

    public static String propertiesStr2JsonStr(String propertiesStr) {
        try (StringReader reader = new StringReader(propertiesStr)) {
            Properties properties = new Properties();
            properties.load(reader);
            return toJsonString(properties);
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalArgumentException("集群属性格式错误");
        }
    }
}
