package io.github.xxd763795151.kcu.beans;

import io.github.xxd763795151.kcu.beans.enums.FilterType;
import java.util.List;
import lombok.Data;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:45:49
 **/
@Data
public class QueryMessage {

    private String topic;

    private int partition;

    private List<Integer> partitions;

    private boolean latest;

    private int latestCount = MessageSearchLimits.DEFAULT_LATEST_COUNT;

    private boolean regex;

    private long startTime;

    private long endTime;

    private long offset;

    private boolean includeConsumers = true;

    private String keyDeserializer;

    private String valueDeserializer;

    private FilterType filter;

    private String value;

    private String headerKey;

    private String headerValue;

    private int filterNumber;
}
