package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.SysPermissionDTO;
import io.github.xxd763795151.kcu.beans.dto.SysRoleDTO;
import io.github.xxd763795151.kcu.beans.dto.SysUserDTO;

/**
 * 登录用户权限管理.
 *
 * @author: xuxd
 * @date: 2023/4/11 21:24
 **/
public interface UserManageService {

    /**
     * 增加权限
     */
    ResponseData addPermission(SysPermissionDTO permissionDTO);

    ResponseData addOrUdpateRole(SysRoleDTO roleDTO);

    ResponseData addOrUpdateUser(SysUserDTO userDTO);

    ResponseData selectRole();

    ResponseData selectPermission();

    ResponseData selectUser();

    ResponseData updateUser(SysUserDTO userDTO);

    ResponseData updateRole(SysRoleDTO roleDTO);

    ResponseData deleteRole(Long id);

    ResponseData deleteUser(Long id);

    ResponseData updatePassword(SysUserDTO userDTO);
}
