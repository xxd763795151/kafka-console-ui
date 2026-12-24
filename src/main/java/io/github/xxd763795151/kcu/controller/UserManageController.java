package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.dto.SysPermissionDTO;
import io.github.xxd763795151.kcu.beans.dto.SysRoleDTO;
import io.github.xxd763795151.kcu.beans.dto.SysUserDTO;
import io.github.xxd763795151.kcu.service.UserManageService;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;

/**
 * @author: xuxd
 * @date: 2023/4/11 21:34
 **/
@RestController
@RequestMapping("/sys/user/manage")
public class UserManageController {

    private final UserManageService userManageService;

    public UserManageController(UserManageService userManageService) {
        this.userManageService = userManageService;
    }

    @Permission({"user-manage:user:add", "user-manage:user:change-role", "user-manage:user:reset-pass"})
    @ControllerLog("新增/更新用户")
    @PostMapping("/user")
    public Object addOrUpdateUser(@RequestBody SysUserDTO userDTO) {
        return userManageService.addOrUpdateUser(userDTO);
    }

    @Permission("user-manage:role:save")
    @ControllerLog("新增/更新角色")
    @PostMapping("/role")
    public Object addOrUpdateRole(@RequestBody SysRoleDTO roleDTO) {
        return userManageService.addOrUdpateRole(roleDTO);
    }

    @ControllerLog("新增权限")
    @PostMapping("/permission")
    public Object addPermission(@RequestBody SysPermissionDTO permissionDTO) {
        return userManageService.addPermission(permissionDTO);
    }

    @Permission("user-manage:role:save")
    @ControllerLog("更新角色")
    @PutMapping("/role")
    public Object updateRole(@RequestBody SysRoleDTO roleDTO) {
        return userManageService.updateRole(roleDTO);
    }

    @Permission({"user-manage:role"})
    @GetMapping("/role")
    public Object selectRole() {
        return userManageService.selectRole();
    }

    @Permission({"user-manage:permission"})
    @GetMapping("/permission")
    public Object selectPermission() {
        return userManageService.selectPermission();
    }

    @Permission({"user-manage:user"})
    @GetMapping("/user")
    public Object selectUser() {
        return userManageService.selectUser();
    }

    @Permission("user-manage:role:del")
    @ControllerLog("删除角色")
    @DeleteMapping("/role")
    public Object deleteRole(@RequestParam("id") Long id) {
        return userManageService.deleteRole(id);
    }

    @Permission("user-manage:user:del")
    @ControllerLog("删除用户")
    @DeleteMapping("/user")
    public Object deleteUser(@RequestParam("id") Long id) {
        return userManageService.deleteUser(id);
    }

    @Permission("user-manage:setting")
    @ControllerLog("更新密码")
    @PostMapping("/user/password")
    public Object updatePassword(@RequestBody SysUserDTO userDTO, HttpServletRequest request) {
        Credentials credentials = (Credentials) request.getAttribute("credentials");
        if (credentials != null && !credentials.isInvalid()) {
            userDTO.setUsername(credentials.getUsername());
        }
        return userManageService.updatePassword(userDTO);
    }
}
