package io.github.xxd763795151.kcu.utils;

import io.github.xxd763795151.kcu.beans.Credentials;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * @author: xuxd
 * @date: 2023/5/14 19:34
 **/
public class AuthUtil {

    public static String generateToken(String secret, Credentials info) {
        String json = ConvertUtil.toJsonString(info);
        String str = json + secret;
        String signature = MD5Util.md5(str);
        return Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)) + "." +
                Base64.getEncoder().encodeToString(signature.getBytes(StandardCharsets.UTF_8));
    }

    public static Credentials parseToken(String secret, String token) {
        if (token == null) {
            return Credentials.INVALID;
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            return Credentials.INVALID;
        }
        try {
            // 旧令牌可能使用不同的 JSON 转义和字段顺序，必须直接校验原文。
            String json = new String(Base64.getDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            String signature = new String(Base64.getDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            if (!signature.equals(MD5Util.md5(json + secret))) {
                return Credentials.INVALID;
            }
            Credentials credentials = JsonMapper.shared().readValue(json, Credentials.class);
            if (credentials == null || credentials.getExpiration() < System.currentTimeMillis()) {
                return Credentials.INVALID;
            }
            return credentials;
        } catch (IllegalArgumentException | JacksonException e) {
            return Credentials.INVALID;
        }
    }
}
