package io.github.xxd763795151.kcu.beans;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import io.github.xxd763795151.kcu.beans.enums.FilterType;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.serialization.Deserializer;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

/** 按请求准备过滤条件，匹配时只读取目标字段。 */
@Getter
@Setter
public class MessageFilter {
    private FilterType filterType = FilterType.NONE;
    private Object searchContent;
    private String headerKey;
    private String headerValue;
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private byte[] headerValueBytes;
    private Deserializer<?> deserializer;
    private boolean containsValue;
    @Setter(AccessLevel.NONE)
    private Pattern pattern;

    public void setHeaderValue(String value) {
        headerValue = value;
        headerValueBytes = StringUtils.isEmpty(value) ? null : value.getBytes(StandardCharsets.UTF_8);
    }

    public static MessageFilter from(QueryMessage query, Map<String, Deserializer<?>> deserializers) {
        var filter = new MessageFilter();
        var type = query.getFilter();
        String format = StringUtils.defaultIfBlank(type == FilterType.KEY
                ? query.getKeyDeserializer() : query.getValueDeserializer(), "String");
        String value = query.getValue();
        if (query.isRegex()) {
            if (type != FilterType.BODY || !"String".equals(format)) {
                throw new IllegalArgumentException("只有 String 类型的消息体支持正则匹配");
            }
            if (StringUtils.isEmpty(value) || value.length() > MessageSearchLimits.MAX_REGEX_LENGTH) {
                throw new IllegalArgumentException("正则表达式长度必须为 1 至 " + MessageSearchLimits.MAX_REGEX_LENGTH + " 个字符");
            }
            try {
                filter.pattern = Pattern.compile(value);
            } catch (PatternSyntaxException ex) {
                throw new IllegalArgumentException("正则表达式无效或包含 RE2/J 不支持的语法");
            }
        }
        if (type == FilterType.HEADER && StringUtils.isNotBlank(query.getHeaderKey())) {
            filter.filterType = type;
            filter.headerKey = query.getHeaderKey();
            if (StringUtils.isNotBlank(query.getHeaderValue())) {
                filter.setHeaderValue(query.getHeaderValue());
            }
        } else if (type == FilterType.KEY || type == FilterType.BODY) {
            if (type == FilterType.KEY && StringUtils.isEmpty(value)) {
                throw new IllegalArgumentException("请输入要查找的 Key");
            }
            if (type == FilterType.BODY && !query.isRegex() && StringUtils.isBlank(value)) {
                return filter;
            }
            filter.filterType = type;
            filter.deserializer = deserializers.get(format);
            filter.containsValue = "String".equals(format);
            try {
                filter.searchContent = switch (format) {
                    case "String" -> value;
                    case "Integer" -> Integer.valueOf(value.trim());
                    case "Long" -> Long.valueOf(value.trim());
                    case "Float" -> Float.valueOf(value);
                    case "Double" -> Double.valueOf(value);
                    default -> throw new IllegalArgumentException("不支持该过滤类型");
                };
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("请输入有效的 " + format + " 数值");
            }
        }
        return filter;
    }

    public boolean matches(ConsumerRecord<byte[], byte[]> record, MessageSearchResult result) {
        if (filterType == FilterType.NONE) {
            return true;
        }
        if (filterType == FilterType.HEADER) {
            for (var header : record.headers().headers(headerKey)) {
                if (headerValueBytes == null || Arrays.equals(header.value(), headerValueBytes)) {
                    return true;
                }
            }
            return false;
        }
        byte[] bytes = filterType == FilterType.KEY ? record.key() : record.value();
        if (bytes == null) {
            return false;
        }
        if (pattern != null && bytes.length > MessageSearchLimits.MAX_REGEX_INPUT_BYTES) {
            result.skipRegexInput();
            return false;
        }
        try {
            Object field = deserializer.deserialize(record.topic(), bytes);
            if (pattern != null) {
                return pattern.matcher((String) field).find();
            }
            return containsValue ? ((String) field).contains((String) searchContent) : searchContent.equals(field);
        } catch (SerializationException ex) {
            // 同一 Topic 可以含不同格式的消息，不符合所选数值类型的字节不匹配。
            return false;
        }
    }
}
