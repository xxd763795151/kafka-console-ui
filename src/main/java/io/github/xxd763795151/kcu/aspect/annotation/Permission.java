package io.github.xxd763795151.kcu.aspect.annotation;

import java.lang.annotation.*;

/**
 * 权限注解，开启认证的时候拥有该权限的用户才能访问对应接口.
 *
 * @author: xuxd
 * @date: 2023/5/17 22:30
 **/
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Permission {

    /** An empty list loads the signed-in user's roles without requiring a specific action. */
    String[] value() default {};
}
