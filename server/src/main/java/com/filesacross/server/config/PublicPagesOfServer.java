package com.filesacross.server.config;

import com.filesacross.core.pages.PublicPagesSwitch;
import io.quarkus.runtime.StartupEvent;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Whether this server has public pages. It has none unless somebody opens them, and in production
 * nobody can: then the server doesn't start. See {@link Settings#PUBLIC_PAGES}.
 */
@ApplicationScoped
public class PublicPagesOfServer implements PublicPagesSwitch {

  private final boolean isOpen;

  @Inject
  PublicPagesOfServer(@ConfigProperty(name = "filesacross.public-pages") Optional<String> value) {
    this(value.orElse(""), String.join(",", ConfigUtils.getProfiles()));
  }

  PublicPagesOfServer(String value, String profile) {
    this.isOpen = Settings.opensPublicPages(value, profile);
  }

  /** Makes this at the start, and not when it is first asked. */
  void start(@Observes StartupEvent event) {}

  @Override
  public boolean isOpen() {
    return isOpen;
  }
}
