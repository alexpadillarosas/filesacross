package com.filesacross.server.access;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Who may call an endpoint. Every endpoint method needs one: a test fails without it, and it is
 * copied to the API document.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Access {

  SignIn signIn();

  /** The roles allowed. Empty means that the endpoint doesn't look at roles. */
  String[] roles() default {};
}
