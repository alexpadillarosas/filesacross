package com.filesacross.core.signin;

/** Whether somebody sees the screens in light or dark colours. */
public enum Mode {
  /** As the computer or phone has it. Everybody starts with this one. */
  SYSTEM,
  LIGHT,
  DARK;

  /**
   * What an account holds.
   *
   * @param version goes up with each choice
   */
  public record Stored(Mode mode, int version) {}
}
