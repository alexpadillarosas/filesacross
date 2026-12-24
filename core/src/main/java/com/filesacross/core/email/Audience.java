package com.filesacross.core.email;

/** Who reads an email. Each {@link Field} says which of them may see it (AD-9). */
public enum Audience {
  /** Our own customers, and whoever is invited to become one. */
  PEOPLE_OF_A_PRACTICE,
  /** Anybody with an account, the Super Admin too, about that own account. */
  ACCOUNT_HOLDER,
  /** Whoever runs the platform. The address is looked up when the email is sent. */
  SUPER_ADMIN
}
