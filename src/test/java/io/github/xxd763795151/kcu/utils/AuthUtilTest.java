package io.github.xxd763795151.kcu.utils;

import io.github.xxd763795151.kcu.beans.Credentials;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class AuthUtilTest {

    // 由 v1.3.1 的 AuthUtil 使用虚构用户生成，保留旧版转义、字段顺序和签名。
    private static final String LEGACY_TOKEN =
            "eyJ1c2VybmFtZSI6Iua1i+ivlVx1MDAzY1x1MDAyNlx1MDAzZFx1MDAzZSIsImV4cGlyYXRpb24iOjQx"
            + "MDI0NDQ4MDAwMDAsImhpZGVDbHVzdGVyUHJvcGVydHkiOnRydWUsInJvbGVJZExpc3QiOlsyLDkwMDcx"
            + "OTkyNTQ3NDA5OTNdfQ==.77+977+9Xsmo77+9Pzlr77+9Ku+/vT7vv73vv70=";

    @Test
    void acceptsOriginalTokenAndPreservesLongRoleIds() {
        Credentials user = AuthUtil.parseToken("compat-test-only", LEGACY_TOKEN);
        assertThat(user.getUsername()).isEqualTo("测试<&=>");
        assertThat(user.getExpiration()).isEqualTo(4102444800000L);
        assertThat(user.isHideClusterProperty()).isTrue();
        assertThat(user.getRoleIdList()).containsExactly(2L, 9007199254740993L);
    }

    @Test
    void newLoginKeepsTheOriginalFieldsAndOmitsNullRoles() {
        Credentials user = new Credentials();
        user.setUsername("管理员<&=>");
        user.setExpiration(System.currentTimeMillis() + 60000);
        String token = AuthUtil.generateToken("test", user);
        byte[] json = Base64.getDecoder().decode(token.substring(0, token.indexOf('.')));
        assertThat(JsonMapper.shared().readTree(json).propertyNames())
                .containsExactlyInAnyOrder("username", "expiration", "hideClusterProperty");
        assertThat(AuthUtil.parseToken("test", token)).isEqualTo(user);
    }

    @Test
    void rejectsExpiredMalformedAndIncorrectlySignedTokens() {
        Credentials expired = new Credentials();
        expired.setUsername("expired");
        expired.setExpiration(1);
        String expiredToken = AuthUtil.generateToken("compat-test-only", expired);
        assertThat(AuthUtil.parseToken("wrong-secret", LEGACY_TOKEN)).isSameAs(Credentials.INVALID);
        for (String token : new String[]{null, "", "a", ".abc", "%%.abc", "e30=.%%", LEGACY_TOKEN + ".", expiredToken}) {
            assertThat(AuthUtil.parseToken("compat-test-only", token)).isSameAs(Credentials.INVALID);
        }
    }
}
