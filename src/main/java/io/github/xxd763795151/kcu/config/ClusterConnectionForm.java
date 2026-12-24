package io.github.xxd763795151.kcu.config;

import com.google.common.net.HostAndPort;
import com.google.common.net.InetAddresses;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.beans.dto.ClusterInfoDTO;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.StreamTokenizer;
import java.io.StringReader;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/** 只校验来自表单的新配置，不改变存量连接的读取方式。 */
@Component
public class ClusterConnectionForm {
    private static final Pattern PROPERTY = Pattern.compile("[\\w.-]+\\s*[=:].*");
    private static final Set<String> LOGIN_MODULES = Set.of(
            "org.apache.kafka.common.security.plain.PlainLoginModule",
            "org.apache.kafka.common.security.scram.ScramLoginModule",
            "com.sun.security.auth.module.Krb5LoginModule",
            "org.apache.kafka.common.security.oauthbearer.OAuthBearerLoginModule");
    private final KafkaConfig config;

    public ClusterConnectionForm(KafkaConfig config) {
        this.config = config;
    }

    public static class InvalidForm extends IllegalArgumentException {
        private InvalidForm(String message) {
            super(message);
        }
    }

    public ClusterInfoDO parse(ClusterInfoDTO dto) {
        validateAddresses(dto.getAddress(), "Broker");
        validateLines(dto.getProperties());
        ClusterInfoDO record;
        Properties props;
        try {
            record = dto.to();
            props = ConvertUtil.toProperties(record.getProperties());
        } catch (RuntimeException e) {
            throw new InvalidForm("属性格式错误，请检查转义字符");
        }
        if (props.containsKey(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG)) {
            validateAddresses(props.getProperty(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG), "Controller");
        }
        for (String key : props.stringPropertyNames()) {
            String value = props.getProperty(key);
            if (key.startsWith("config.providers") || key.equals("security.providers")
                    || key.equals("metric.reporters") || key.endsWith(".class") || key.endsWith(".classes")
                    || key.equals("partition.assignment.strategy") || key.endsWith(".serializer")
                    || key.endsWith(".deserializer") || key.equals("sasl.kerberos.kinit.cmd") || key.endsWith(".url")
                    || key.contains("${") || value.contains("${")) {
                throw new InvalidForm("连接属性不允许指定扩展类、配置提供器、外部命令或 URL");
            }
            if ("sasl.jaas.config".equals(key)) {
                validateLogin(value.trim());
            }
            if (key.endsWith(".timeout.ms")) {
                try {
                    if (Integer.parseInt(value) <= 0) {
                        throw new NumberFormatException();
                    }
                } catch (NumberFormatException e) {
                    throw new InvalidForm("超时属性必须为正整数（毫秒）");
                }
            }
        }
        String apiTimeout = props.getProperty(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG);
        String requestTimeout = props.getProperty(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG,
                String.valueOf(ContextConfig.DEFAULT_REQUEST_TIMEOUT_MS));
        if (apiTimeout != null && Integer.parseInt(apiTimeout) < Integer.parseInt(requestTimeout)) {
            throw new InvalidForm("default.api.timeout.ms 不能小于 request.timeout.ms");
        }
        return record;
    }

    private void validateLines(String text) {
        if (text == null) {
            return;
        }
        boolean continuation = false;
        for (String line : text.lines().toList()) {
            String trimmed = line.stripLeading();
            if (!continuation) {
                if (trimmed.isBlank() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                    continue;
                }
                if (!PROPERTY.matcher(trimmed).matches()) {
                    throw new InvalidForm("属性格式错误，请按每行 key=value 填写");
                }
            }
            int i = line.length();
            while (i > 0 && line.charAt(i - 1) == '\\') {
                i--;
            }
            continuation = (line.length() - i) % 2 != 0;
        }
        if (continuation) {
            throw new InvalidForm("属性末行存在未完成的续行");
        }
    }

    private void validateAddresses(String addresses, String type) {
        if (addresses == null || addresses.isBlank()) {
            throw new InvalidForm("请填写 " + type + " 地址");
        }
        for (String raw : addresses.split(",", -1)) {
            String address = raw.trim();
            try {
                var target = HostAndPort.fromString(address).requireBracketsForIPv6();
                String host = target.getHost();
                if (!target.hasPort() || target.getPort() == 0 ||
                        !(host.contains(":") ? InetAddresses.isInetAddress(host)
                                : host.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]*"))) {
                    throw new IllegalArgumentException();
                }
            } catch (IllegalArgumentException e) {
                throw new InvalidForm(type + " 地址格式错误，请使用 host:port，多个地址以逗号分隔");
            }
            var allowed = config.getAllowedBootstrapAddresses();
            if (!allowed.isEmpty() && allowed.stream().noneMatch(address::equalsIgnoreCase)) {
                throw new InvalidForm(type + " 地址不在允许连接的范围内");
            }
        }
    }

    private void validateLogin(String value) {
        // 与 Kafka JAAS 解析器使用相同的分词规则，引号内的分号是属性值的一部分。
        var tokens = new StreamTokenizer(new StringReader(value));
        tokens.slashSlashComments(true);
        tokens.slashStarComments(true);
        tokens.wordChars('-', '-');
        tokens.wordChars('_', '_');
        tokens.wordChars('$', '$');
        try {
            if (tokens.nextToken() != StreamTokenizer.TT_WORD || !LOGIN_MODULES.contains(tokens.sval)) {
                throw new InvalidForm("请使用受支持的 SASL 登录模块");
            }
            if (tokens.nextToken() != StreamTokenizer.TT_WORD ||
                    !Set.of("required", "requisite", "sufficient", "optional").contains(tokens.sval.toLowerCase(Locale.ROOT))) {
                throw new InvalidForm("请检查 SASL 登录模块控制标记");
            }
            while (tokens.nextToken() != ';') {
                if (tokens.sval == null || tokens.nextToken() != '=' ||
                        tokens.nextToken() == StreamTokenizer.TT_EOF || tokens.sval == null) {
                    throw new InvalidForm("请检查 SASL 登录属性及结尾分号");
                }
            }
            if (tokens.nextToken() != StreamTokenizer.TT_EOF) {
                throw new InvalidForm("只允许配置一个 SASL 登录模块");
            }
        } catch (IOException e) {
            throw new InvalidForm("SASL 登录属性格式错误");
        }
    }
}
