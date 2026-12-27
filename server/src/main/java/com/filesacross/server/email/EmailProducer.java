package com.filesacross.server.email;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.email.EmailReports;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Links;
import com.filesacross.core.email.SendingAddress;
import com.filesacross.server.aws.SesEmailSender;
import com.filesacross.server.aws.SqsEmailReports;
import com.filesacross.server.config.Settings;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Chooses how emails are sent: with Amazon SES in production, and only there. */
class EmailProducer {

  private final String email;

  EmailProducer(@ConfigProperty(name = "filesacross.email") String email) {
    this.email = email;
  }

  @Produces
  @Singleton
  EmailSender sender() {
    return isReallySent()
        ? new SesEmailSender(SesEmailSender.SOCKET)
        : new RecordingEmailSender(Path.of(email));
  }

  @Produces
  @Singleton
  EmailReports reports() {
    return isReallySent() ? new SqsEmailReports(SesEmailSender.SOCKET) : new NoReports();
  }

  @Produces
  @Singleton
  SendingAddress sendingAddress(
      @ConfigProperty(name = "filesacross.sending-address") String address) {
    return new SendingAddress(address);
  }

  @Produces
  @Singleton
  Links links(
      @ConfigProperty(name = "filesacross.staff-origin") String staffOrigin,
      @ConfigProperty(name = "filesacross.visitor-origin") String visitorOrigin) {
    return new Links(staffOrigin, visitorOrigin);
  }

  /** Asked again here, because the server can be started in more than one way. */
  @Produces
  @Singleton
  LinkKeys linkKeys(
      @ConfigProperty(name = "filesacross.link-key-version") int version,
      @ConfigProperty(name = "filesacross.link-key") String key,
      @ConfigProperty(name = "filesacross.link-key-before") Optional<String> before) {
    var profile = String.join(",", ConfigUtils.getProfiles());
    Settings.checkLinkKey(key, profile);
    before.ifPresent(old -> Settings.checkLinkKey(old, profile));
    return new LinkKeys(version, key, before.orElse(null));
  }

  private boolean isReallySent() {
    return Settings.sendsEmail(email, String.join(",", ConfigUtils.getProfiles()));
  }

  /** Nobody reports anything about recorded emails. */
  private static class NoReports implements EmailReports {
    @Override
    public List<Report> next() {
      return List.of();
    }

    @Override
    public void remove(Report report) {
      throw new IllegalStateException("There are no reports");
    }
  }
}
