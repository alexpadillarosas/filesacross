package com.filesacross.server.staff;

import com.filesacross.server.config.Settings;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Whether Staff can print a form and attach the signed paper. As {@link FormByEmail}, it is off
 * unless somebody turns it on, and in production nobody can: then the server doesn't start. What
 * was confirmed before can be seen and sent in any case.
 */
@ApplicationScoped
public class PaperFormSwitch {

  private final boolean isOn;

  @Inject
  PaperFormSwitch(
      @ConfigProperty(name = "filesacross.paper-form.enabled") Optional<String> enabled) {
    this(enabled.orElse(""), String.join(",", ConfigUtils.getProfiles()));
  }

  PaperFormSwitch(String enabled, String profile) {
    this.isOn = Settings.takesPaperForms(enabled, profile);
  }

  /** Makes this at the start, and not when it is first asked. */
  void start(@Observes StartupEvent event) {}

  public boolean isOn() {
    return isOn;
  }
}
