package com.filesacross.transfers.requests;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Everything that one Request needs from one person now, and until when somebody put a call off.
 *
 * @param all also the calls that were put off, in the order of {@link TaskReason}
 * @param oldPracticeUntil the day on which the calls to the Old Practice come back, or null when
 *     they aren't put off now
 * @param patientUntil the same for those to the Patient or whoever signed
 */
public record Needs(List<Need> all, LocalDate oldPracticeUntil, LocalDate patientUntil) {

  /**
   * That somebody put the calls off, as it is stored.
   *
   * @param until the day on which they come back
   * @param keys of the calls that there were then
   */
  record PutOff(LocalDate until, Set<String> keys) {}

  /**
   * A day counts only as long as there is no other call than those that whoever chose it saw. So
   * nothing has to remove an old one.
   *
   * @param forOldPractice or null, and so is the next one
   * @param today at the practice
   */
  static Needs of(List<Need> all, PutOff forOldPractice, PutOff forPatient, LocalDate today) {
    return new Needs(
        all,
        untilOf(all, CallAbout.OLD_PRACTICE, forOldPractice, today),
        untilOf(all, CallAbout.PATIENT, forPatient, today));
  }

  private static LocalDate untilOf(
      List<Need> all, CallAbout about, PutOff putOff, LocalDate today) {
    if (putOff == null || !putOff.until().isAfter(today)) {
      return null;
    }
    var keys = keys(all, about);
    return !keys.isEmpty() && putOff.keys().containsAll(keys) ? putOff.until() : null;
  }

  private static List<String> keys(List<Need> all, CallAbout about) {
    return all.stream().filter(one -> one.reason().call() == about).map(Need::key).toList();
  }

  List<String> keys(CallAbout about) {
    return keys(all, about);
  }

  /** The day on which the calls come back, or null when they aren't put off now. */
  public LocalDate until(CallAbout about) {
    return switch (about) {
      case OLD_PRACTICE -> oldPracticeUntil;
      case PATIENT -> patientUntil;
    };
  }

  /** What is a task now. Only calls can be put off. */
  public List<Need> shown() {
    return all.stream()
        .filter(one -> one.reason().call() == null || until(one.reason().call()) == null)
        .toList();
  }

  /** Whether it has a row in "Needs you". */
  public boolean isAction() {
    return !shown().isEmpty();
  }

  /** The first day on which a call comes back, or null when none is put off. */
  public LocalDate callAgainOn() {
    return Stream.of(CallAbout.values())
        .map(this::until)
        .filter(Objects::nonNull)
        .min(LocalDate::compareTo)
        .orElse(null);
  }

  /**
   * Stands for the calls that a page shows, so that nobody puts off one that they didn't see. It is
   * so short that nobody can find out from it when somebody proposed another address: too many
   * moments have the same one.
   *
   * @return null when there is none
   */
  public String version(CallAbout about) {
    var keys = new ArrayList<>(keys(about));
    if (keys.isEmpty()) {
      return null;
    }
    keys.sort(null);
    try {
      var hash =
          MessageDigest.getInstance("SHA-256")
              .digest(String.join("\n", keys).getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(hash, 3));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }
}
