package com.filesacross.server.architecture.broken.server.files;

import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import java.util.UUID;

/**
 * Has the name of the one class that may write and read a file without the vault. It may do nothing
 * else with one.
 */
public class LocalScanStore {

  Object writesAndReads(FileStore store, UUID name) {
    store.add(Place.EVIDENCE, name, new byte[0]);
    return store.read(Place.EVIDENCE, name, 1);
  }

  void removesAndLocks(FileStore store, UUID name) {
    store.remove(Place.EVIDENCE, name);
    store.lock(Place.EVIDENCE, name);
  }
}
