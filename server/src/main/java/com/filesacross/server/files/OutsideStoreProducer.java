package com.filesacross.server.files;

import com.filesacross.core.outside.OutsideStore;
import com.filesacross.server.aws.S3OutsideStore;
import com.filesacross.server.config.Settings;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import java.nio.file.Path;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Chooses where the log outside the database lies, by the same setting as the files. */
class OutsideStoreProducer {

  @Produces
  @ApplicationScoped
  OutsideStore outsideStore(@ConfigProperty(name = "filesacross.files") String files) {
    return Settings.keepsFilesAtAws(files, String.join(",", ConfigUtils.getProfiles()))
        ? new S3OutsideStore(S3OutsideStore.SOCKET)
        : new LocalOutsideStore(Path.of(files, "outside-log"));
  }
}
