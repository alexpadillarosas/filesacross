package com.filesacross.core.details;

/** The states and territories, each with the time zone that most of it uses. */
public enum AustralianState {
  NSW("Australia/Sydney"),
  VIC("Australia/Melbourne"),
  QLD("Australia/Brisbane"),
  SA("Australia/Adelaide"),
  WA("Australia/Perth"),
  TAS("Australia/Hobart"),
  ACT("Australia/Sydney"),
  NT("Australia/Darwin");

  private final String usualTimeZone;

  AustralianState(String usualTimeZone) {
    this.usualTimeZone = usualTimeZone;
  }

  public String usualTimeZone() {
    return usualTimeZone;
  }
}
