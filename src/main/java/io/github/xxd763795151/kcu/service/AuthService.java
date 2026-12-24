package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.LoginUserDTO;

/**
 * @author: xuxd
 * @date: 2023/5/14 19:00
 **/
public interface AuthService {

    ResponseData login(LoginUserDTO userDTO);

    boolean ownDataAuthority();
}
