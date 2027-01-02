package com.filesacross.transfers.pages;

import com.filesacross.core.pages.PublicBodies;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;

/** The public bodies that patients know. */
@ApplicationScoped
public class HealthBodies implements PublicBodies {

  @Override
  public List<String> insideWords() {
    return List.of(
        "medicare",
        "ahpra",
        "mygov",
        "myhealthrecord",
        "myhealthrecords",
        "healthdirect",
        "servicesaustralia",
        // Every website of a government ends like this, such as "health-gov-au".
        "govau",
        "nswhealth",
        "qldhealth",
        "queenslandhealth");
  }

  /** "Impact Health" and "Pelvic Health" are others. */
  @Override
  public List<String> atTheStartOfWords() {
    return List.of("acthealth", "nthealth", "sahealth", "tashealth", "vichealth", "wahealth");
  }

  /** "Mendis" and "Standish" are names of people. */
  @Override
  public List<String> wholeWords() {
    return List.of("ndis", "myndis");
  }
}
