package io.github.xxd763795151.kcu.beans.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

public record GroupOffsetInput(String topic, Integer partition, String offset) {
    // Jackson 默认会将小数截断为整数。保留原始文本，避免对另一个分区执行位点操作。
    @JsonCreator
    public static GroupOffsetInput fromJson(@JsonProperty("topic") String topic,
                                            @JsonProperty("partition") String partition,
                                            @JsonProperty("offset") String offset) {
        try {
            return new GroupOffsetInput(topic, Integer.valueOf(partition), offset);
        } catch (NumberFormatException ex) {
            // 交给 GroupOffsets.parseOffsets 统一返回分区校验错误。
            return new GroupOffsetInput(topic, null, offset);
        }
    }
}
