package io.github.xxd763795151.kcu.filter;

import io.github.xxd763795151.kcu.beans.Credentials;

/**
 * @author: xuxd
 * @date: 2023/5/17 23:02
 **/
public class CredentialsContext {
    private static final ThreadLocal<Credentials> CREDENTIALS = new ThreadLocal<>();

    public static void set(Credentials credentials) {
        CREDENTIALS.set(credentials);
    }

    public static Credentials get() {
        return CREDENTIALS.get();
    }

    public static void remove() {
        CREDENTIALS.remove();
    }
}
