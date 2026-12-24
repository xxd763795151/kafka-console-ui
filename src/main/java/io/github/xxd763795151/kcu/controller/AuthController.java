package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.LoginUserDTO;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.service.AuthService;
import org.springframework.web.bind.annotation.*;

/**
 * @author: xuxd
 * @date: 2023/5/11 18:54
 **/
@RestController
@RequestMapping("/auth")
public class AuthController {


    private final AuthConfig authConfig;

    private final AuthService authService;

    public AuthController(AuthConfig authConfig, AuthService authService) {
        this.authConfig = authConfig;
        this.authService = authService;
    }

    @GetMapping("/enable")
    public boolean enable() {
        return authConfig.isEnable();
    }

    @PostMapping("/login")
    public ResponseData login(@RequestBody LoginUserDTO userDTO) {
        return authService.login(userDTO);
    }

    @GetMapping("/own/data/auth")
    public boolean ownDataAuthority() {
        return authService.ownDataAuthority();
    }
}
