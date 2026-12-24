package io.github.xxd763795151.kcu.beans.vo;

import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import java.util.List;
import lombok.Data;
import lombok.ToString;
import org.apache.commons.lang3.StringUtils;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2022-01-04 19:16:11
 **/
@Data
@ToString(onlyExplicitlyIncluded = true)
public class ClusterInfoVO {

    @ToString.Include
    private Long id;

    private String clusterName;

    private String address;

    private List<String> properties;

    private String updateTime;

    public static ClusterInfoVO from(ClusterInfoDO infoDO) {
        ClusterInfoVO vo = new ClusterInfoVO();
        vo.setId(infoDO.getId());
        vo.setClusterName(infoDO.getClusterName());
        vo.setAddress(infoDO.getAddress());
        vo.setUpdateTime(infoDO.getUpdateTime());
        if (StringUtils.isNotBlank(infoDO.getProperties())) {
            vo.setProperties(ConvertUtil.jsonStr2List(infoDO.getProperties()));
        }
        return vo;

    }
}
