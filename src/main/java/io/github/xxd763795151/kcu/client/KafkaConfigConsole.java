package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterUserScramCredentialsOptions;
import org.apache.kafka.clients.admin.DescribeUserScramCredentialsOptions;
import org.apache.kafka.clients.admin.ScramCredentialInfo;
import org.apache.kafka.clients.admin.ScramMechanism;
import org.apache.kafka.clients.admin.UserScramCredentialAlteration;
import org.apache.kafka.clients.admin.UserScramCredentialDeletion;
import org.apache.kafka.clients.admin.UserScramCredentialUpsertion;
import org.apache.kafka.clients.admin.UserScramCredentialsDescription;
import org.apache.kafka.common.config.SaslConfigs;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

/** 当前集群的 SCRAM 用户和凭据。 */
public class KafkaConfigConsole extends KafkaConsole {
    private static final int DEFAULT_ITERATIONS = 4096;

    public KafkaConfigConsole(KafkaConfig config) {
        super(config);
    }

    public Set<String> getUserList(List<String> users) {
        // 定时清理任务依赖完整的用户名集合，查询失败时必须向调用方抛出异常。
        return getUserDetailList(users).keySet();
    }

    public Map<String, UserScramCredentialsDescription> getUserDetailList(List<String> users) {
        return withAdminClient(admin -> describeUsers(admin, users));
    }

    private Map<String, UserScramCredentialsDescription> describeUsers(Admin admin, List<String> users) {
        var options = withTimeoutMs(new DescribeUserScramCredentialsOptions());
        return await(admin.describeUserScramCredentials(users, options).all(), options.timeoutMs());
    }

    public void addOrUpdateUser(String name, String password) {
        var properties = ContextConfigHolder.CONTEXT_CONFIG.get().getProperties();
        var mechanisms = properties.getProperty(SaslConfigs.SASL_MECHANISM, "");
        var changes = new ArrayList<UserScramCredentialAlteration>();
        for (String value : mechanisms.split(",", -1)) {
            var mechanism = ScramMechanism.fromMechanismName(value.trim());
            if (mechanism == ScramMechanism.UNKNOWN) {
                throw new IllegalArgumentException("不支持的 SCRAM 认证机制");
            }
            var credential = new ScramCredentialInfo(mechanism, DEFAULT_ITERATIONS);
            changes.add(new UserScramCredentialUpsertion(name, credential, password));
        }
        withAdminClient(admin -> alterUsers(admin, changes));
    }

    public void deleteUser(String name) {
        withAdminClient(admin -> {
            var user = describeUsers(admin, List.of(name)).get(name);
            if (user == null || user.credentialInfos().isEmpty()) {
                return null;
            }
            var changes = user.credentialInfos().stream()
                    .<UserScramCredentialAlteration>map(info -> new UserScramCredentialDeletion(name, info.mechanism()))
                    .toList();
            return alterUsers(admin, changes);
        });
    }

    private Void alterUsers(Admin admin, List<UserScramCredentialAlteration> changes) {
        var options = withTimeoutMs(new AlterUserScramCredentialsOptions());
        return await(admin.alterUserScramCredentials(changes, options).all(), options.timeoutMs());
    }
}
