package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.UploadStore;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.server.aws.S3UploadStore;
import com.filesacross.server.aws.UploadHelper;
import com.filesacross.server.config.Settings;
import com.filesacross.server.config.Settings.Uploads;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import java.util.Optional;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Chooses where browsers send files to, and whether they can at all. In production the store is
 * always the same one, so switching uploads off later never leaves a file behind.
 */
class UploadStoreProducer {

  private final String uploads;
  private final Uploads kind;

  @Inject
  UploadStoreProducer(@ConfigProperty(name = "filesacross.uploads") Optional<String> uploads) {
    this(
        uploads.orElse(""),
        Settings.uploads(uploads.orElse(""), String.join(",", ConfigUtils.getProfiles())));
  }

  UploadStoreProducer(String uploads, Uploads kind) {
    this.uploads = uploads;
    this.kind = kind;
  }

  @Produces
  @ApplicationScoped
  UploadSwitch uploadSwitch() {
    var isOn = kind != Uploads.OFF && kind != Uploads.OFF_IN_PRODUCTION;
    return () -> isOn;
  }

  @Produces
  @ApplicationScoped
  UploadStore uploadStore() {
    return switch (kind) {
      case AWS, OFF_IN_PRODUCTION -> new S3UploadStore(S3UploadStore.SOCKET);
      case LOCAL -> new LocalUploadStore(LocalUploadStore.HELPER, uploads);
      case OFF ->
          new UploadHelper(_ -> {
            throw new TemporarilyUnavailableException("There is no upload store");
          });
    };
  }
}
