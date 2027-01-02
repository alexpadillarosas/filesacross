package com.filesacross.server.files;

import com.filesacross.core.files.UploadStore;
import com.filesacross.server.testing.TestUploads;
import java.time.Clock;

class TestUploadsTest extends UploadStoreCases {

  private final TestUploads uploads = new TestUploads(Clock.systemUTC());

  @Override
  UploadStore store() {
    return uploads;
  }

  @Override
  boolean put(String address, byte[] content) {
    return uploads.put(address, content);
  }
}
