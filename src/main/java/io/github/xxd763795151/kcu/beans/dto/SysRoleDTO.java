package io.github.xxd763795151.kcu.beans.dto;

import io.github.xxd763795151.kcu.beans.dos.SysRoleDO;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.CollectionUtils;

import java.util.List;

/**
 * @author: xuxd
 * @date: 2023/4/11 21:17
 **/
@Data
public class SysRoleDTO {

    private Long id;

    private String roleName;

    private String description;

    private List<String> permissionIds;

    public SysRoleDO toDO() {
        SysRoleDO roleDO = new SysRoleDO();
        roleDO.setId(this.id);
        roleDO.setRoleName(this.roleName);
        roleDO.setDescription(this.description);
        if (!CollectionUtils.isEmpty(permissionIds)) {
            roleDO.setPermissionIds(StringUtils.join(this.permissionIds, ","));
        }
        return roleDO;
    }
}
