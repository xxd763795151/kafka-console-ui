package io.github.xxd763795151.kcu.exception;

/**
 * @author: xuxd
 * @date: 2023/5/17 23:08
 **/
public class UnAuthorizedException extends RuntimeException{

    public UnAuthorizedException(String message) {
        super(message);
    }
}
