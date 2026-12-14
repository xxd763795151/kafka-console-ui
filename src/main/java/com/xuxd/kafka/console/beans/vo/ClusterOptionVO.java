package com.xuxd.kafka.console.beans.vo;

import com.xuxd.kafka.console.beans.dos.ClusterInfoDO;
import com.xuxd.kafka.console.utils.ConvertUtil;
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
