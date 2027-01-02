package com.filesacross.core.files;

/**
 * Whether anybody can send files. It comes from the environment and is no setting of the Super
 * Admin: it stays off in production until everything exists that a file goes through afterwards
 * (D-94, open). Removing files goes on without it.
 */
@FunctionalInterface
public interface UploadSwitch {

  boolean isOn();
}
