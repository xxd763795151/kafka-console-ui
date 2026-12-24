package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.vo.MessageDetailVO;

import java.util.List;

public interface MessageConsumerService {
    record Query(String topic, Integer partition, Long offset, String groupId, Boolean all, String confirmationToken) {
        public Query {
            all = Boolean.TRUE.equals(all);
        }
    }

    record Row(String groupId, String status, String committedOffset, String error) {}

    record Result(int total, String confirmationToken, List<Row> rows, String warning) {}

    ResponseData<Result> query(Query query);

    void populateLegacyConsumers(MessageDetailVO detail);
}
