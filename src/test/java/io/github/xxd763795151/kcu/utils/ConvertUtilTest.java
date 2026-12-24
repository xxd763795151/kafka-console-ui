package io.github.xxd763795151.kcu.utils;

import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.beans.vo.ClusterInfoVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConvertUtilTest {

    @Test
    void missingPropertiesAlwaysProduceIndependentEmptySettings() {
        for (String value : new String[]{null, "", "  \n", "null", "  null ", "{}"}) {
            var first = ConvertUtil.toProperties(value);
            assertThat(first).isEmpty();
            first.setProperty("client.id", "other");
            assertThat(ConvertUtil.toProperties(value)).isEmpty();
            assertThat(ConvertUtil.jsonStr2List(value)).isEmpty();
        }
    }

    @Test
    void preservesOldEscapesOrderAndStringValuesInBothViews() {
        var cluster = new ClusterInfoDO();
        cluster.setProperties("""
                {"sasl.jaas.config":"user\\u003d\\"中文\\u0026\\";","request.timeout.ms":6000,
                 "enable.idempotence":true,"client.id":"0001","ssl.truststore.location":"C:\\\\data\\\\test"}
                """);
        var context = ContextConfig.from(cluster);
        assertThat(context.getRequestTimeoutMs()).isEqualTo(6000);
        assertThat(context.getProperties()).containsEntry("sasl.jaas.config", "user=\"中文&\";")
                .containsEntry("enable.idempotence", "true").containsEntry("client.id", "0001")
                .containsEntry("ssl.truststore.location", "C:\\data\\test");
        assertThat(ClusterInfoVO.from(cluster).getProperties()).containsExactly(
                "sasl.jaas.config=user=\"中文&\";", "request.timeout.ms=6000",
                "enable.idempotence=true", "client.id=0001", "ssl.truststore.location=C:\\data\\test");
    }

    @Test
    void formValuesRoundTripIncludingEmptyStringsAndLineBreaks() {
        String json = ConvertUtil.propertiesStr2JsonStr("client.id=甲<&=>\nkey=first\\nsecond\nempty=");
        assertThat(ConvertUtil.toProperties(json)).containsEntry("client.id", "甲<&=>")
                .containsEntry("key", "first\nsecond").containsEntry("empty", "");
    }

    @Test
    void malformedPropertiesAreRejectedWithoutExposingValues() {
        for (String json : new String[]{"{\"key\":\"private-value\"", "{\"key\":null}",
                "{\"key\":{}}", "{\"key\":[]}", "{\"key\":\"private-value\",\"key\":\"other\"}", "{} {}"}) {
            assertThatThrownBy(() -> ConvertUtil.toProperties(json)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("private-value").hasNoCause();
        }
    }
}
