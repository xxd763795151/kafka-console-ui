package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ForwardMessage;
import io.github.xxd763795151.kcu.beans.QueryMessage;
import io.github.xxd763795151.kcu.beans.dto.QuerySendStatisticsDTO;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.SendMessage;

import java.util.List;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:43:26
 **/
public interface MessageService {

    ResponseData searchByTime(QueryMessage queryMessage);

    ResponseData searchByOffset(QueryMessage queryMessage);

    ResponseData searchDetail(QueryMessage queryMessage);

    ResponseData deserializerList();

    ResponseData send(SendMessage message);

    ResponseData sendWithHeader(SendMessage message);

    ResponseData resend(SendMessage message);

    ResponseData delete(List<QueryMessage> messages);

    ResponseData sendStatisticsByTime(QuerySendStatisticsDTO request);

    ResponseData forward(ForwardMessage message);
}
