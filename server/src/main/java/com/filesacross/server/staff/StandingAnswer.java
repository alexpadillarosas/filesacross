package com.filesacross.server.staff;

import com.filesacross.core.identity.Identity;
import com.filesacross.core.identity.Standing;
import java.util.List;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/**
 * What the people of a practice see of its checks.
 *
 * @param version goes up with each change that ends the checks, so the higher one is newer
 * @param checked it is checked, so it may send
 * @param stopped it was checked, and can't send since a change
 * @param changed what is different from the checked details. Empty when it was changed back
 */
@Schema(
    name = "Standing",
    requiredProperties = {"version", "checked", "stopped", "changed"})
public record StandingAnswer(
    int version, boolean checked, boolean stopped, List<Identity.Part> changed) {

  static StandingAnswer of(Standing standing) {
    return new StandingAnswer(
        standing.version(), standing.isChecked(), standing.isStopped(), standing.changed());
  }
}
