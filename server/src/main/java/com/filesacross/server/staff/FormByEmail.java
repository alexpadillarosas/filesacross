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
 * Whether Staff can email a form. It is off unless somebody turns it on, and in production nobody
 * can: then the server doesn't start. Links that were emailed before go on in any case.
 */
@ApplicationScoped
public class FormByEmail {

  private final boolean isOn;

  @Inject
  FormByEmail(
      @ConfigProperty(name = "filesacross.form-by-email.enabled") Optional<String> enabled) {
    this(enabled.orElse(""), String.join(",", ConfigUtils.getProfiles()));
  }

  FormByEmail(String enabled, String profile) {
    this.isOn = Settings.emailsForms(enabled, profile);
  }

  /** Makes this at the start, and not when it is first asked. */
  void start(@Observes StartupEvent event) {}

  public boolean isOn() {
    return isOn;
  }
}
