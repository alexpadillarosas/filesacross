package com.filesacross.transfers.requests;

import jakarta.enterprise.context.ApplicationScoped;
import java.security.SecureRandom;

/**
 * Makes the short codes by which people name a Request, such as 7KQ-4TX. They come by chance and
 * mean nothing. They are no secret.
 */
@ApplicationScoped
public class References {

  /**
   * None that look alike, such as 0 and O, or 5 and S, and no vowels, so that no word comes about.
   */
  private static final String SIGNS = "23456789CDFGHJKMNPQRTVWXY";

  private static final int LENGTH = 6;

  private final SecureRandom random = new SecureRandom();

  /** It can be in use already, which only the database knows. */
  public String next() {
    var signs = new StringBuilder();
    random.ints(LENGTH, 0, SIGNS.length()).forEach(place -> signs.append(SIGNS.charAt(place)));
    return signs.insert(LENGTH / 2, '-').toString();
  }
}
