package io.github.xxd763795151.kcu.beans;

import io.github.xxd763795151.kcu.utils.KafkaAdminResults;

/** Kafka 写操作的结果。只有原样重发需要将成功时的元数据返回给调用方。 */
public record KafkaOperationResult(boolean success, String message) {
    public static KafkaOperationResult ok() {
        return new KafkaOperationResult(true, "");
    }

    public static KafkaOperationResult failed(String message) {
        return new KafkaOperationResult(false, message);
    }

    public static KafkaOperationResult failed(Exception error) {
        return failed(KafkaAdminResults.reason(error));
    }

    public ResponseData<Void> toResponse() {
        var response = new ResponseData<Void>();
        return success ? response.success() : response.failed(message);
    }
}
