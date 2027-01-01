package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FileCheck;
import com.filesacross.core.files.ScanResults;
import com.filesacross.core.files.UploadStore;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.server.aws.CheckHelper;
import com.filesacross.server.aws.S3UploadStore;
import com.filesacross.server.aws.ScanHelper;
import com.filesacross.server.aws.UploadHelper;
import com.filesacross.server.config.Settings;
import com.filesacross.server.config.Settings.Uploads;
import io.quarkus.runtime.configuration.ConfigUtils;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Chooses where browsers send files to, whether they can at all, and who scans and checks the
 * files. One setting decides all of it, and production starts only with the real ones ({@link
 * Settings#uploads}). There they are always the same, so switching uploads off later never leaves a
 * file behind.
 */
@Singleton
class UploadStoreProducer {

  private final String uploads;
  private final Uploads kind;

  /** Only on this computer. It hears of each file from the store there. */
  private LocalScanner scanner;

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
      case LOCAL -> new LocalUploadStore(LocalUploadStore.HELPER, uploads, scanner()::note);
      case OFF ->
          new UploadHelper(_ -> {
            throw new TemporarilyUnavailableException("There is no upload store");
          });
    };
  }

  private synchronized LocalScanner scanner() {
    if (scanner == null) {
      scanner =
          new LocalScanner(
              question ->
                  LocalUploadStore.ask(LocalUploadStore.HELPER, uploads, Map.of(), question, true),
              new LocalFiles(uploads));
    }
    return scanner;
  }

  @Produces
  @ApplicationScoped
  ScanResults scanResults() {
    return switch (kind) {
      case AWS, OFF_IN_PRODUCTION -> new ScanHelper(ScanHelper.SOCKET);
      case LOCAL -> scanner();
      case OFF -> new NoScanner();
    };
  }

  @Produces
  @ApplicationScoped
  FileCheck fileCheck() {
    return switch (kind) {
      case AWS, OFF_IN_PRODUCTION ->
          new CheckHelper(CheckHelper.FETCH_SOCKET, CheckHelper.CHECK_SOCKET);
      case LOCAL -> new LocalFiles(uploads);
      case OFF ->
          new CheckHelper(
              _ -> {
                throw new TemporarilyUnavailableException("There is no upload store");
              },
              _ -> "");
    };
  }

  /** Without a store there is nothing to scan. */
  private static class NoScanner implements ScanResults {

    @Override
    public List<Result> next() {
      return List.of();
    }

    @Override
    public void remove(Result result) {
      throw new IllegalStateException("There was no result");
    }

    @Override
    public void scanAgain(UUID storedName) {
      throw new TemporarilyUnavailableException("There is no virus scanner");
    }
  }
}
