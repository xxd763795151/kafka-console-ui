package io.github.xxd763795151.kcu.beans.dto;

import io.github.xxd763795151.kcu.beans.QueryMessage;
import io.github.xxd763795151.kcu.beans.MessageSearchLimits;
import io.github.xxd763795151.kcu.beans.enums.FilterType;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:17:59
 **/
@Data
public class QueryMessageDTO {

    private String topic;

    private int partition;

    private List<Integer> partitions;

    private boolean latest;

    private int latestCount = MessageSearchLimits.DEFAULT_LATEST_COUNT;

    private boolean regex;

    private Date startTime;

    private Date endTime;

    private Long offset;

    private boolean includeConsumers = true;

    private String keyDeserializer;

    private String valueDeserializer;

    private String filter;

    private String value;

    private String headerKey;

    private String headerValue;

    private int filterNumber;

    public QueryMessage toQueryMessage() {
        QueryMessage queryMessage = new QueryMessage();
        queryMessage.setTopic(topic);
        queryMessage.setPartition(partition);
        queryMessage.setPartitions(partitions);
        queryMessage.setLatest(latest);
        queryMessage.setLatestCount(latestCount);
        queryMessage.setRegex(regex);
        queryMessage.setIncludeConsumers(includeConsumers);
        if (startTime != null) {
            queryMessage.setStartTime(startTime.getTime());
        }
        if (endTime != null) {
            queryMessage.setEndTime(endTime.getTime());
        }

        if (offset != null) {
            queryMessage.setOffset(offset);
        }

        queryMessage.setKeyDeserializer(keyDeserializer);
        queryMessage.setValueDeserializer(valueDeserializer);

        if (StringUtils.isNotBlank(filter)) {
            queryMessage.setFilter(FilterType.valueOf(filter.toUpperCase(Locale.ROOT)));
        } else {
            queryMessage.setFilter(FilterType.NONE);
        }
        if (regex || queryMessage.getFilter() == FilterType.KEY) {
            queryMessage.setValue(value);
        } else if (StringUtils.isNotBlank(value)) {
            queryMessage.setValue(value.trim());
        }
        if (StringUtils.isNotBlank(headerKey)) {
            queryMessage.setHeaderKey(headerKey.trim());
        }
        if (StringUtils.isNotBlank(headerValue)) {
            queryMessage.setHeaderValue("__dlq.errors.group".equals(queryMessage.getHeaderKey()) ? headerValue : headerValue.trim());
        }
        queryMessage.setFilterNumber(filterNumber);

        return queryMessage;
    }
}
