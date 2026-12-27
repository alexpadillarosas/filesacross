package com.filesacross.server.files;

import com.filesacross.core.files.FileStore;
import com.filesacross.server.aws.S3FileStore;
import com.filesacross.server.config.Settings;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import java.nio.file.Path;
import java.time.Clock;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Chooses where files lie: in Amazon S3 in production, and only there. */
class FileStoreProducer {

  @Produces
  @ApplicationScoped
  FileStore fileStore(@ConfigProperty(name = "filesacross.files") String files, Clock clock) {
    return Settings.keepsFilesAtAws(files, String.join(",", ConfigUtils.getProfiles()))
        ? new S3FileStore(S3FileStore.SOCKET)
        : new LocalFileStore(Path.of(files), clock);
  }
}
