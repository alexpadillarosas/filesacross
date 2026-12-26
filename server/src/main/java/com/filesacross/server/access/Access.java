package com.filesacross.server.access;

import com.filesacross.core.gate.Action;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Who may call an endpoint. Every endpoint method needs one: without it a test fails and {@link
 * AccessFilter} refuses every call. It is copied to the API document.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Access {

  /** What the endpoint does. The gate decides who may do that. */
  Action action();

  /** The same decision in words, for the API document. A test compares it with the gate. */
  SignIn signIn();

  /** The roles allowed. Empty means that the endpoint doesn't look at roles. */
  String[] roles() default {};
}
