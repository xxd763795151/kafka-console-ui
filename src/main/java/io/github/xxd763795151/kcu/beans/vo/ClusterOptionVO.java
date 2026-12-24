package io.github.xxd763795151.kcu.beans.vo;

import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.CommonClientConfigs;

public record ClusterOptionVO(Long id, String clusterName, boolean enableSasl) {
    public static ClusterOptionVO from(ClusterInfoDO cluster) {
        boolean enableSasl = StringUtils.isNotBlank(cluster.getProperties())
                && ConvertUtil.toProperties(cluster.getProperties())
                .getProperty(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, "").startsWith("SASL_");
        return new ClusterOptionVO(cluster.getId(), cluster.getClusterName(), enableSasl);
    }
}
