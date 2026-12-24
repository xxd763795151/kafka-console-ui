package io.github.xxd763795151.kcu.schedule;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.beans.dos.KafkaUserDO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.dao.ClusterInfoMapper;
import io.github.xxd763795151.kcu.dao.KafkaUserMapper;
import io.github.xxd763795151.kcu.utils.SaslUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import io.github.xxd763795151.kcu.client.KafkaConfigConsole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-06 16:22:33
 **/
@Slf4j
@Component
public class KafkaAclSchedule {

    private final KafkaUserMapper userMapper;

    private final KafkaConfigConsole configConsole;

    private final ClusterInfoMapper clusterInfoMapper;

    public KafkaAclSchedule(ObjectProvider<KafkaUserMapper> userMapper,
        ObjectProvider<KafkaConfigConsole> configConsole, ObjectProvider<ClusterInfoMapper> clusterInfoMapper) {
        this.userMapper = userMapper.getIfAvailable();
        this.configConsole = configConsole.getIfAvailable();
        this.clusterInfoMapper = clusterInfoMapper.getIfAvailable();
    }

    @Scheduled(cron = "${cron.clear-dirty-user}")
    public void clearDirtyKafkaUser() {
        try {
            log.info("Start clear dirty data for kafka user from database.");
            List<ClusterInfoDO> clusterInfoDOS = clusterInfoMapper.selectList(null);
            List<Long> clusterInfoIds = new ArrayList<>();
            for (ClusterInfoDO infoDO : clusterInfoDOS) {
                ContextConfigHolder.CONTEXT_CONFIG.set(ContextConfig.from(infoDO));
                if (SaslUtil.isEnableSasl() && SaslUtil.isEnableScram()) {
                    log.info("Start clear cluster: {}", infoDO.getClusterName());
                    Set<String> userSet = configConsole.getUserList(null);
                    QueryWrapper<KafkaUserDO> queryWrapper = new QueryWrapper<>();
                    queryWrapper.eq("cluster_info_id", infoDO.getId());
                    userMapper.selectList(queryWrapper).forEach(u -> {
                        if (!userSet.contains(u.getUsername())) {
                            log.info("clear user: {} from database.", u.getUsername());
                            try {
                                userMapper.deleteById(u.getId());
                            } catch (Exception e) {
                                log.error("清理 Kafka 用户记录失败，记录 ID={}，异常类型={}", u.getId(), e.getClass().getSimpleName());
                            }
                        }
                    });
                    clusterInfoIds.add(infoDO.getId());
                }
            }
            if (!clusterInfoIds.isEmpty()) {
                log.info("Clear the cluster id {}, which not found.", clusterInfoIds);
                QueryWrapper<KafkaUserDO> wrapper = new QueryWrapper<>();
                wrapper.notIn("cluster_info_id", clusterInfoIds);
                userMapper.delete(wrapper);
            }
            log.info("Clear end.");
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }
}
