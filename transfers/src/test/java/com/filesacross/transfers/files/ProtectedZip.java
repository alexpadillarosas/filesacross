package com.filesacross.transfers.files;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.CRC32;

/** A ZIP with one file and a password, in the oldest and most common way (PKWARE, "ZipCrypto"). */
final class ProtectedZip {

  private static final short VERSION = 20;
  private static final short ENCRYPTED = 1;
  private static final short STORED = 0;

  /** 1 January 2026, as ZIP files count. */
  private static final short DATE = (46 << 9) | (1 << 5) | 1;

  private int first = 0x12345678;
  private int second = 0x23456789;
  private int third = 0x34567890;

  private ProtectedZip(String password) {
    for (byte one : password.getBytes(UTF_8)) {
      update(one);
    }
  }

  static byte[] of(String name, byte[] content, String password) throws IOException {
    CRC32 sum = new CRC32();
    sum.update(content);
    int check = (int) sum.getValue();
    ByteBuffer plain = ByteBuffer.allocate(12 + content.length);
    // Eleven bytes that should be random, and one by which a program knows the right password.
    plain.position(11).put((byte) (check >>> 24)).put(content);
    byte[] secret = new ProtectedZip(password).encrypt(plain.array());

    byte[] file = name.getBytes(UTF_8);
    ByteArrayOutputStream zip = new ByteArrayOutputStream();
    zip.write(little(30).putInt(0x04034b50).put(common(check, secret, content, file)).array());
    zip.write(file);
    zip.write(secret);
    int directory = zip.size();
    zip.write(
        little(46)
            .putInt(0x02014b50)
            .putShort(VERSION)
            .put(common(check, secret, content, file))
            .array());
    zip.write(file);
    int length = zip.size() - directory;
    zip.write(
        little(22)
            .putInt(0x06054b50)
            .putInt(0)
            .putShort((short) 1)
            .putShort((short) 1)
            .putInt(length)
            .putInt(directory)
            .array());
    return zip.toByteArray();
  }

  /** What the beginning of a file and its line in the directory share. */
  private static byte[] common(int check, byte[] secret, byte[] content, byte[] name) {
    return little(26)
        .putShort(VERSION)
        .putShort(ENCRYPTED)
        .putShort(STORED)
        .putShort((short) 0)
        .putShort(DATE)
        .putInt(check)
        .putInt(secret.length)
        .putInt(content.length)
        .putShort((short) name.length)
        .array();
  }

  private static ByteBuffer little(int size) {
    return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
  }

  private byte[] encrypt(byte[] plain) {
    byte[] secret = new byte[plain.length];
    for (int at = 0; at < plain.length; at++) {
      int key = (third & 0xffff) | 2;
      secret[at] = (byte) (plain[at] ^ ((key * (key ^ 1)) >>> 8));
      update(plain[at]);
    }
    return secret;
  }

  private void update(byte plain) {
    first = step(first, plain);
    second = (second + (first & 0xff)) * 134775813 + 1;
    third = step(third, (byte) (second >>> 24));
  }

  private static int step(int sum, byte next) {
    int value = (sum ^ next) & 0xff;
    for (int bit = 0; bit < 8; bit++) {
      value = (value & 1) == 0 ? value >>> 1 : (value >>> 1) ^ 0xedb88320;
    }
    return (sum >>> 8) ^ value;
  }
}
