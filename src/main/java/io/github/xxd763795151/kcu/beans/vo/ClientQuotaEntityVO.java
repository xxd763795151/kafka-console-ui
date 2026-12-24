package io.github.xxd763795151.kcu.beans.vo;

import lombok.Data;
import org.apache.kafka.common.quota.ClientQuotaEntity;
import org.apache.kafka.server.config.QuotaConfig;

import java.util.Locale;
import java.util.Map;

/**
 * @author 晓东哥哥
 */
@Data
public class ClientQuotaEntityVO {

    private String user;

    private String client;

    private String ip;

    private String consumerRate;

    private String producerRate;

    private String requestPercentage;

    public static ClientQuotaEntityVO from(ClientQuotaEntity entity, Map<String, Double> config) {
        ClientQuotaEntityVO entityVO = new ClientQuotaEntityVO();
        Map<String, String> entries = entity.entries();
        entityVO.setUser(entries.get(ClientQuotaEntity.USER));
        entityVO.setClient(entries.get(ClientQuotaEntity.CLIENT_ID));
        entityVO.setIp(entries.get(ClientQuotaEntity.IP));
        entityVO.setConsumerRate(convert(config.get(QuotaConfig.CONSUMER_BYTE_RATE_OVERRIDE_CONFIG)));
        entityVO.setProducerRate(convert(config.get(QuotaConfig.PRODUCER_BYTE_RATE_OVERRIDE_CONFIG)));
        var percentage = config.get(QuotaConfig.REQUEST_PERCENTAGE_OVERRIDE_CONFIG);
        entityVO.setRequestPercentage(percentage == null ? "" : percentage.toString());
        return entityVO;
    }

    private static String convert(Double value) {
        if (value == null) {
            return "";
        }
        if (value < 1024) {
            return value + " Byte";
        }
        if (value < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", value / 1024);
        }
        return String.format(Locale.ROOT, "%.1f MB", value / (1024 * 1024));
    }
}
