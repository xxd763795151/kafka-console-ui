package io.github.xxd763795151.kcu.aspect;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.config.LogConfig;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * @author 晓东哥哥
 */
@Slf4j
@Order(-1)
@Aspect
@Component
public class ControllerLogAspect {

    private final LogConfig logConfig;

    public ControllerLogAspect(LogConfig logConfig) {
        this.logConfig = logConfig;
    }

    @Around(value = "@annotation(controllerLog)", argNames = "joinPoint,controllerLog")
    public Object around(ProceedingJoinPoint joinPoint, ControllerLog controllerLog) throws Throwable {
        if (!logConfig.isPrintControllerLog()) {
            return joinPoint.proceed();
        }

        // 请求、响应和异常均可能包含凭据，审计只记录操作元数据。
        Credentials credentials = CredentialsContext.get();
        String actor = credentials == null ? "-" : StringUtils.replaceChars(credentials.getUsername(), "\r\n", "  ");
        String operation = StringUtils.defaultIfBlank(controllerLog.value(), joinPoint.getSignature().getName());
        long start = System.nanoTime();
        String outcome = "异常";
        try {
            Object result = joinPoint.proceed();
            outcome = result instanceof ResponseData<?> response && response.getCode() != ResponseData.SUCCESS_CODE
                    ? "失败" : "成功";
            return result;
        } finally {
            log.info("[{}] 操作={} 结果={} 耗时={} ms", actor, operation, outcome,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        }
    }
}
