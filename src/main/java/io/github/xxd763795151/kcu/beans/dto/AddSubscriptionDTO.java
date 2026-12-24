package io.github.xxd763795151.kcu.beans.dto;

import lombok.Data;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-21 15:43:56
 **/
@Data
public class AddSubscriptionDTO {

    private String groupId;

    private String groupType;

    private String topic;
}
