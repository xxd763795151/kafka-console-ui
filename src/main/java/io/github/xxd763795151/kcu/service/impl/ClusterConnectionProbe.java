package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.service.ClusterConnectionTestService.Endpoint;
import io.github.xxd763795151.kcu.service.ClusterConnectionTestService.Report;
import jakarta.annotation.PreDestroy;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.common.errors.AuthenticationException;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.*;

import static java.util.concurrent.TimeUnit.*;
import static org.apache.kafka.clients.admin.AdminClientConfig.*;

@Component
class ClusterConnectionProbe {
    private final Duration budget;

    ClusterConnectionProbe() {
        this(Duration.ofSeconds(15));
    }

    ClusterConnectionProbe(Duration budget) {
        this.budget = budget;
    }

    // DNS、登录及 Admin.create 都可能同步阻塞。限制工作线程数，超时请求不排队。
    private final ExecutorService workers = new ThreadPoolExecutor(0, 8, 30, SECONDS,
            new SynchronousQueue<>(), r -> {
                var thread = new Thread(r, "cluster-connection-test");
                thread.setDaemon(true);
                return thread;
            });

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    Report test(ContextConfig context) {
        long start = System.nanoTime();
        long deadline = start + budget.toNanos();
        var broker = check(KafkaConsole.brokerProperties(context), false, deadline);
        Endpoint controller = null;
        if (context.getProperties().containsKey(BOOTSTRAP_CONTROLLERS_CONFIG)) {
            var props = new Properties();
            props.putAll(context.getProperties());
            props.remove(BOOTSTRAP_SERVERS_CONFIG);
            props.putIfAbsent(REQUEST_TIMEOUT_MS_CONFIG, context.getRequestTimeoutMs());
            controller = check(props, true, deadline);
        }
        return new Report(broker, controller, NANOSECONDS.toMillis(System.nanoTime() - start));
    }

    private Endpoint check(Properties props, boolean controller, long deadline) {
        Future<Endpoint> task = null;
        try {
            remainingMs(deadline);
            task = workers.submit(() -> connect(props, controller, deadline));
            return task.get(Math.max(0L, deadline - System.nanoTime()), NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed("测试已中断");
        } catch (RejectedExecutionException e) {
            return failed("连接测试繁忙，请稍后重试");
        } catch (ExecutionException | TimeoutException e) {
            return failed(reason(e));
        } finally {
            if (task != null && !task.isDone()) {
                task.cancel(true);
            }
        }
    }

    Admin createAdmin(Properties props) {
        return Admin.create(props);
    }

    private Endpoint connect(Properties props, boolean controller, long deadline) throws Exception {
        int timeout = Math.min(remainingMs(deadline), Integer.parseInt(props.get(REQUEST_TIMEOUT_MS_CONFIG).toString()));
        props.put(REQUEST_TIMEOUT_MS_CONFIG, timeout);
        Admin admin = createAdmin(props);
        try {
            if (controller) {
                return describe(admin, false, true, timeout, deadline);
            }
            try {
                return describe(admin, true, false, timeout, deadline);
            } catch (UnsupportedVersionException e) {
                return describe(admin, false, false, timeout, deadline);
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof UnsupportedVersionException)) {
                    throw e;
                }
                return describe(admin, false, false, timeout, deadline);
            }
        } finally {
            boolean interrupted = Thread.interrupted();
            try {
                admin.close(Duration.ofNanos(Math.min(SECONDS.toNanos(1), Math.max(0L, deadline - System.nanoTime()))));
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private Endpoint describe(Admin admin, boolean includeFenced, boolean controller, int timeout, long deadline)
            throws Exception {
        int callTimeout = Math.min(timeout, remainingMs(deadline));
        long callDeadline = System.nanoTime() + MILLISECONDS.toNanos(callTimeout);
        var options = new DescribeClusterOptions().includeFencedBrokers(includeFenced).timeoutMs(callTimeout);
        var result = admin.describeCluster(options);
        var nodes = result.nodes().get(remainingMs(callDeadline), MILLISECONDS);
        var id = result.clusterId().get(remainingMs(callDeadline), MILLISECONDS);
        if (id == null || id.isBlank()) {
            return failed("未获取到集群 ID，无法验证连接");
        }
        if (controller) {
            return new Endpoint(true, id, null, null, "已连通");
        }
        if (nodes.isEmpty()) {
            return failed("未获取到 Broker 信息，请检查连接及权限");
        }
        int fenced = (int) nodes.stream().filter(Node::isFenced).count();
        return new Endpoint(true, id, nodes.size() - fenced, includeFenced ? fenced : null,
                includeFenced ? "已连通" : "已连通，当前版本不支持查询隔离状态");
    }

    private int remainingMs(long deadline) throws TimeoutException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        long left = NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (left <= 0) {
            throw new TimeoutException();
        }
        return (int) left;
    }

    private Endpoint failed(String reason) {
        return new Endpoint(false, null, null, null, reason);
    }

    private String reason(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof AuthenticationException) {
                return "认证失败，请检查 SASL 或 SSL 配置";
            }
            if (e instanceof AuthorizationException) {
                return "Kafka 拒绝访问，请检查集群权限";
            }
            if (e instanceof UnsupportedVersionException) {
                return "当前集群版本不支持此查询";
            }
            if (e instanceof TimeoutException || e instanceof org.apache.kafka.common.errors.TimeoutException) {
                return "连接超时，请检查地址、网络和安全协议";
            }
            if (e instanceof ConfigException || e instanceof IllegalArgumentException) {
                return "客户端配置无效，请检查地址和连接属性";
            }
        }
        return "无法连接，请检查地址、网络及认证配置";
    }
}
