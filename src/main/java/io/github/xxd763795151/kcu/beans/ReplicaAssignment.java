package io.github.xxd763795151.kcu.beans;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.Data;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-11-19 17:07:50
 **/
@Data
public class ReplicaAssignment {

    private long version = 1L;

    private List<Partition> partitions;

    private long interBrokerThrottle = -1;

    @Data
    public static class Partition {
        private String topic;

        private int partition;

        private List<Integer> replicas;

        @JsonProperty("log_dirs")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private List<String> logDirs;
    }
}
