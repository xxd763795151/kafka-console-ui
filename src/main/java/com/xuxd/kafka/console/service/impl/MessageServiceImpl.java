package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.*;
import com.xuxd.kafka.console.beans.dos.ClusterInfoDO;
import com.xuxd.kafka.console.beans.dto.QuerySendStatisticsDTO;
import com.xuxd.kafka.console.beans.enums.FilterType;
import com.xuxd.kafka.console.beans.vo.ConsumerRecordVO;
import com.xuxd.kafka.console.beans.vo.MessageDetailVO;
import com.xuxd.kafka.console.beans.vo.QuerySendStatisticsVO;
import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.dao.ClusterInfoMapper;
import com.xuxd.kafka.console.service.ClusterRoleRelationService;
import com.xuxd.kafka.console.service.ConsumerService;
import com.xuxd.kafka.console.service.MessageService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import kafka.console.ConsumerConsole;
import kafka.console.MessageConsole;
import kafka.console.TopicConsole;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.admin.RecordsToDelete;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Service;
import scala.Tuple2;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:43:44
 **/
@Slf4j
@Service
public class MessageServiceImpl implements MessageService, ApplicationContextAware {

    @Autowired
    private MessageConsole messageConsole;

    @Autowired
    private TopicConsole topicConsole;

    @Autowired
    private ConsumerConsole consumerConsole;

    @Autowired
    private ClusterInfoMapper clusterInfoMapper;

    @Autowired
    private ClusterRoleRelationService clusterRoles;

    private ApplicationContext applicationContext;

    private Map<String, Deserializer> deserializerDict = new HashMap<>();

    {
        deserializerDict.put("ByteArray", new ByteArrayDeserializer());
        deserializerDict.put("Integer", new IntegerDeserializer());
        deserializerDict.put("String", new StringDeserializer());
        deserializerDict.put("Float", new FloatDeserializer());
        deserializerDict.put("Double", new DoubleDeserializer());
        deserializerDict.put("Byte", new BytesDeserializer());
        deserializerDict.put("Long", new LongDeserializer());
    }

    public static String defaultDeserializer = "String";

    @Override
    public ResponseData searchByTime(QueryMessage queryMessage) {
        ContextConfig context = ContextConfigHolder.CONTEXT_CONFIG.get();
        int connectionTimeoutMs = context == null ? ContextConfig.DEFAULT_REQUEST_TIMEOUT_MS : context.getRequestTimeoutMs();
        MessageSearchLimits limits = MessageSearchLimits.forRequest(queryMessage.getFilterNumber(), connectionTimeoutMs);
        return searchByTime(queryMessage, limits);
    }

    ResponseData searchByTime(QueryMessage queryMessage, MessageSearchLimits limits) {
        if (queryMessage.getStartTime() > queryMessage.getEndTime()) {
            return ResponseData.create().failed("开始时间不能晚于结束时间");
        }

        Object searchContent = null;
        String headerKey = null;
        String headerValue = null;
        MessageFilter filter = new MessageFilter();
        FilterType filterType = queryMessage.getFilter() == null ? FilterType.NONE : queryMessage.getFilter();
        switch (filterType) {
            case BODY:
                if (StringUtils.isBlank(queryMessage.getValue())) {
                    filterType = FilterType.NONE;
                    queryMessage.setFilter(FilterType.NONE);
                } else {
                    if (StringUtils.isBlank(queryMessage.getValueDeserializer())) {
                        queryMessage.setValueDeserializer(defaultDeserializer);
                    }
                    switch (queryMessage.getValueDeserializer()) {
                        case "String":
                            searchContent = String.valueOf(queryMessage.getValue());
                            filter.setContainsValue(true);
                            break;
                        case "Integer":
                            searchContent = Integer.valueOf(queryMessage.getValue());
                            break;
                        case "Float":
                            searchContent = Float.valueOf(queryMessage.getValue());
                            break;
                        case "Double":
                            searchContent = Double.valueOf(queryMessage.getValue());
                            break;
                        case "Long":
                            searchContent = Long.valueOf(queryMessage.getValue());
                            break;
                        default:
                            throw new IllegalArgumentException("Message body type not support.");
                    }
                }
                break;
            case HEADER:
                headerKey = queryMessage.getHeaderKey();
                if (StringUtils.isBlank(headerKey)) {
                    filterType = FilterType.NONE;
                    queryMessage.setFilter(FilterType.NONE);
                } else {
                    if (StringUtils.isNotBlank(queryMessage.getHeaderValue())) {
                        headerValue = String.valueOf(queryMessage.getHeaderValue());
                    }
                }
                break;
            default:
                break;
        }

        Deserializer deserializer = deserializerDict.get(queryMessage.getValueDeserializer());
        filter.setFilterType(filterType);
        filter.setSearchContent(searchContent);
        filter.setDeserializer(deserializer);
        filter.setHeaderKey(headerKey);
        filter.setHeaderValue(headerValue);

        Set<TopicPartition> partitions = getPartitions(queryMessage);
        long startTime = System.currentTimeMillis();
        MessageSearchResult searchResult = messageConsole.searchBy(
                partitions, queryMessage.getStartTime(), queryMessage.getEndTime(), limits, filter);
        long costMs = System.currentTimeMillis() - startTime;
        log.info("search message by time, scanned={}, returned={}, bytes={}, truncated={}, costMs={}",
                searchResult.getSearchNum(), searchResult.getRecords().size(),
                searchResult.getResultBytes(), searchResult.isTruncated(), costMs);
        if (searchResult.isFailed()) {
            String message = StringUtils.defaultIfBlank(searchResult.getErrorMessage(), "消息检索失败，请检查集群连接和权限");
            return ResponseData.create().failed(message);
        }

        List<ConsumerRecordVO> vos = searchResult.getRecords();
        Map<String, Object> res = new HashMap<>();
        res.put("maxNum", limits.returnLimit());
        res.put("realNum", vos.size());
        res.put("searchNum", searchResult.getSearchNum());
        res.put("scanLimit", limits.scanLimit());
        res.put("maxBytes", limits.maxListBytes());
        res.put("resultBytes", searchResult.getResultBytes());
        res.put("timeoutMs", limits.timeoutMs());
        res.put("costMs", costMs);
        res.put("truncated", searchResult.isTruncated());
        res.put("truncationReason", searchResult.primaryTruncationReason());
        res.put("truncationReasons", new ArrayList<>(searchResult.getTruncationReasons()));
        res.put("truncationMessage", searchResult.buildTruncationMessage(limits));
        res.put("failedPartitions", searchResult.getFailedPartitions());
        res.put("data", vos);
        return ResponseData.create().data(res).success();
    }

    @Override
    public ResponseData searchByOffset(QueryMessage queryMessage) {
        try {
            Map<TopicPartition, ConsumerRecord<byte[], byte[]>> recordMap = searchRecordByOffset(queryMessage);
            return ResponseData.create()
                    .data(recordMap.values().stream().map(ConsumerRecordVO::fromConsumerRecord).collect(Collectors.toList()))
                    .success();
        } catch (RuntimeException ex) {
            log.error("searchByOffset failed: {}", ex.getClass().getSimpleName());
            return ResponseData.create().failed(KafkaAdminResults.reason(ex));
        }
    }

    @Override
    public ResponseData searchDetail(QueryMessage queryMessage) {
        if (queryMessage.getPartition() == -1) {
            throw new IllegalArgumentException();
        }
        if (StringUtils.isBlank(queryMessage.getKeyDeserializer())) {
            queryMessage.setKeyDeserializer(defaultDeserializer);
        }

        if (StringUtils.isBlank(queryMessage.getValueDeserializer())) {
            queryMessage.setValueDeserializer(defaultDeserializer);
        }

        Map<TopicPartition, ConsumerRecord<byte[], byte[]>> recordMap = searchRecordByOffset(queryMessage);
        ConsumerRecord<byte[], byte[]> record = recordMap.get(new TopicPartition(queryMessage.getTopic(), queryMessage.getPartition()));
        if (record != null) {
            MessageDetailVO vo = new MessageDetailVO();
            vo.setTopic(record.topic());
            vo.setPartition(record.partition());
            vo.setOffset(record.offset());
            vo.setTimestamp(record.timestamp());
            vo.setTimestampType(record.timestampType().name());
            try {
                vo.setKey(deserializerDict.get(queryMessage.getKeyDeserializer()).deserialize(queryMessage.getTopic(), record.key()));
            } catch (Exception e) {
                vo.setKey("KeyDeserializer Error: " + e.getMessage());
            }
            try {
                vo.setValue(deserializerDict.get(queryMessage.getValueDeserializer()).deserialize(queryMessage.getTopic(), record.value()));
            } catch (Exception e) {
                vo.setValue("ValueDeserializer Error: " + e.getMessage());
            }

            record.headers().forEach(header -> {
                MessageDetailVO.HeaderVO headerVO = new MessageDetailVO.HeaderVO();
                headerVO.setKey(header.key());
                headerVO.setValue(header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8));
                vo.getHeaders().add(headerVO);
            });

            // 为了尽量保持代码好看，不直接注入另一个service层的实现类了
            Set<String> groupIds = applicationContext.getBean(ConsumerService.class).getSubscribedGroups(record.topic()).getData();
            Collection<ConsumerConsole.TopicPartitionConsumeInfo> consumerDetail = consumerConsole.getConsumerDetail(groupIds);

            List<MessageDetailVO.ConsumerVO> consumerVOS = new LinkedList<>();
            consumerDetail.forEach(consumerInfo -> {
                if (consumerInfo.topicPartition().equals(new TopicPartition(record.topic(), record.partition()))) {
                    MessageDetailVO.ConsumerVO consumerVO = new MessageDetailVO.ConsumerVO();
                    consumerVO.setGroupId(consumerInfo.getGroupId());
                    consumerVO.setStatus(consumerInfo.getConsumerOffset() <= record.offset() ? "unconsume" : "consumed");
                    consumerVOS.add(consumerVO);
                }
            });

            vo.setConsumers(consumerVOS);
            return ResponseData.create().data(vo).success();
        }
        return ResponseData.create().failed("Not found message detail.");
    }

    @Override
    public ResponseData deserializerList() {
        return ResponseData.create().data(deserializerDict.keySet()).success();
    }

    @Override
    public ResponseData send(SendMessage message) {
        messageConsole.send(message.getTopic(), message.getPartition(), message.getKey(), message.getBody(), message.getNum());
        return ResponseData.create().success();
    }

    @Override
    public ResponseData sendWithHeader(SendMessage message) {
        String[] headerKeys = message.getHeaders().stream().map(SendMessage.Header::getHeaderKey).toArray(String[]::new);
        String[] headerValues = message.getHeaders().stream().map(SendMessage.Header::getHeaderValue).toArray(String[]::new);
//        log.info("send with header:keys{},values{}",headerKeys, headerValues);
        Tuple2<Object, String> tuple2 = messageConsole.send(message.getTopic(),
                message.getPartition(),
                message.getKey(),
                message.getBody(),
                message.getNum(),
                headerKeys,
                headerValues,
                message.isSync());
        return (boolean) tuple2._1 ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2);
    }

    @Override
    public ResponseData resend(SendMessage message) {
        TopicPartition partition = new TopicPartition(message.getTopic(), message.getPartition());
        Map<TopicPartition, Object> offsetTable = new HashMap<>(1, 1.0f);
        offsetTable.put(partition, message.getOffset());
        Map<TopicPartition, ConsumerRecord<byte[], byte[]>> recordMap = messageConsole.searchBy(offsetTable);
        if (recordMap.isEmpty()) {
            return ResponseData.create().failed("Get message failed.");
        }
        ConsumerRecord<byte[], byte[]> record = recordMap.get(partition);
        ProducerRecord<byte[], byte[]> producerRecord = new ProducerRecord<>(record.topic(), record.partition(), record.key(), record.value(), record.headers());
        Tuple2<Object, String> tuple2 = messageConsole.sendSync(producerRecord);
        boolean success = (boolean) tuple2._1();
        return success ? ResponseData.create().success("success: " + tuple2._2()) : ResponseData.create().failed(tuple2._2());
    }

    @Override
    public ResponseData delete(List<QueryMessage> messages) {
        Map<TopicPartition, RecordsToDelete> params = new HashMap<>(messages.size(), 1f);

        messages.forEach(message -> {
            params.put(new TopicPartition(message.getTopic(), message.getPartition()), RecordsToDelete.beforeOffset(message.getOffset()));
        });
        Tuple2<Object, String> tuple2 = messageConsole.delete(params);
        boolean success = (boolean) tuple2._1();
        return success ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override
    public ResponseData sendStatisticsByTime(QuerySendStatisticsDTO request) {

        if (request.getPartition() != null && request.getPartition().contains(-1)) {
            request.setPartition(Collections.emptySet());
        }

        Map<Integer, Long> startOffsetMap = topicConsole.getOffsetForTimestamp(request.getTopic(), request.getStartTime().getTime()).
                entrySet().stream().collect(Collectors.toMap(e -> e.getKey().partition(), Map.Entry::getValue, (e1, e2) -> e2));
        Map<Integer, Long> endOffsetMap = topicConsole.getOffsetForTimestamp(request.getTopic(), request.getEndTime().getTime()).
                entrySet().stream().collect(Collectors.toMap(e -> e.getKey().partition(), Map.Entry::getValue, (e1, e2) -> e2));

        Map<Integer, Long> diffOffsetMap = endOffsetMap.entrySet().stream().
                collect(Collectors.toMap(e -> e.getKey(),
                        e -> Arrays.asList(e.getValue(), startOffsetMap.getOrDefault(e.getKey(), 0L)).
                                stream().reduce((a, b) -> a - b).get()));

        if (CollectionUtils.isNotEmpty(request.getPartition())) {
            Iterator<Map.Entry<Integer, Long>> iterator = diffOffsetMap.entrySet().iterator();
            while (iterator.hasNext()) {
                Integer partition = iterator.next().getKey();
                if (!request.getPartition().contains(partition)) {
                    iterator.remove();
                }
            }
        }

        Long total = diffOffsetMap.values().stream().reduce(0L, (a, b) -> a + b);
        QuerySendStatisticsVO vo = new QuerySendStatisticsVO();
        vo.setTopic(request.getTopic());
        vo.setTotal(total);
        vo.setDetail(diffOffsetMap);
        vo.setStartTime(QuerySendStatisticsVO.format(request.getStartTime()));
        vo.setEndTime(QuerySendStatisticsVO.format(request.getEndTime()));

        return ResponseData.create().data(vo).success();
    }

    @Override
    public ResponseData forward(ForwardMessage message) {
        ContextConfig source = ContextConfigHolder.CONTEXT_CONFIG.get();
        clusterRoles.requireClusterAccess(source.getClusterInfoId());
        clusterRoles.requireClusterAccess(message.getTargetClusterId());

        ClusterInfoDO clusterInfoDO = clusterInfoMapper.selectById(message.getTargetClusterId());
        if (clusterInfoDO == null) {
            return ResponseData.create().failed("Target cluster not found.");
        }
        ContextConfig target = ContextConfig.from(clusterInfoDO);
        SendMessage sendMessage = message.getMessage();
        TopicPartition topicPartition = new TopicPartition(sendMessage.getTopic(), sendMessage.getPartition());
        ConsumerRecord<byte[], byte[]> consumerRecord = messageConsole
                .searchBy(Map.of(topicPartition, sendMessage.getOffset())).get(topicPartition);
        if (consumerRecord == null) {
            return ResponseData.create().failed("Source message not found.");
        }

        String topic = StringUtils.defaultIfEmpty(message.getTargetTopic(), sendMessage.getTopic());
        ProducerRecord<byte[], byte[]> record = new ProducerRecord<>(topic,
                message.isSamePartition() ? consumerRecord.partition() : null,
                consumerRecord.key(),
                consumerRecord.value(),
                consumerRecord.headers());

        try {
            ContextConfigHolder.CONTEXT_CONFIG.set(target);
            Tuple2<Object, String> result = messageConsole.sendSync(record);
            return (boolean) result._1() ? ResponseData.create().success()
                    : ResponseData.create().failed("转发失败，请检查目标集群连接、权限及分区配置");
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.set(source);
        }
    }

    private Map<TopicPartition, ConsumerRecord<byte[], byte[]>> searchRecordByOffset(QueryMessage queryMessage) {
        Set<TopicPartition> partitions = getPartitions(queryMessage);

        Map<TopicPartition, Object> offsetTable = new HashMap<>();
        partitions.forEach(tp -> {
            offsetTable.put(tp, queryMessage.getOffset());
        });
        Map<TopicPartition, ConsumerRecord<byte[], byte[]>> recordMap = messageConsole.searchBy(offsetTable);
        return recordMap;
    }

    private Set<TopicPartition> getPartitions(QueryMessage queryMessage) {
        Set<TopicPartition> partitions = new HashSet<>();
        if (queryMessage.getPartition() != -1) {
            partitions.add(new TopicPartition(queryMessage.getTopic(), queryMessage.getPartition()));
        } else {
            List<TopicDescription> list = topicConsole.getTopicList(Collections.singleton(queryMessage.getTopic()));
            if (CollectionUtils.isEmpty(list)) {
                throw new IllegalArgumentException("Can not find topic info.");
            }
            Set<TopicPartition> set = list.get(0).partitions().stream()
                    .map(tp -> new TopicPartition(queryMessage.getTopic(), tp.partition())).collect(Collectors.toSet());
            partitions.addAll(set);
        }
        return partitions;
    }

    @Override
    public void setApplicationContext(ApplicationContext context) throws BeansException {
        this.applicationContext = context;
    }
}
