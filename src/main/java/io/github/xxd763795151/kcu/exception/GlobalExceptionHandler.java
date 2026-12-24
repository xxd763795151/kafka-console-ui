package io.github.xxd763795151.kcu.exception;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.KafkaException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;

import jakarta.servlet.http.HttpServletRequest;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-19 14:32:18
 **/
@Slf4j
@ControllerAdvice(basePackages = "io.github.xxd763795151.kcu.controller")
public class GlobalExceptionHandler {

    private static final String INTERNAL_ERROR_MESSAGE = "操作失败，请稍后重试或联系管理员";

    @ResponseStatus(code = HttpStatus.FORBIDDEN)
    @ExceptionHandler(value = UnAuthorizedException.class)
    @ResponseBody
    public Object unAuthorizedExceptionHandler(HttpServletRequest req, Exception ex) {
        log.warn("操作权限校验失败");
        return ResponseData.create().failed("无权限执行此操作");
    }

    @ExceptionHandler(KafkaException.class)
    @ResponseBody
    public ResponseData<Void> kafkaExceptionHandler(KafkaException ex) {
        return new ResponseData<Void>().failed(KafkaAdminResults.reason(ex));
    }

    @ExceptionHandler(value = Exception.class)
    @ResponseBody
    public Object exceptionHandler(HttpServletRequest req, Exception ex) {

        // SQL、请求绑定和 Kafka 异常的消息及 cause 可能包含原始连接配置。
        StackTraceElement[] stack = ex.getStackTrace();
        log.error("操作异常，类型={}，位置={}", ex.getClass().getName(), stack.length == 0 ? "-" : stack[0]);
        return ResponseData.create().failed(INTERNAL_ERROR_MESSAGE);
    }
}
