package com.filesacross.core.files;

import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The kinds of files that somebody can send, by the end of their name. This is the only place that
 * names them, for the server and for the pages, and the Super Admin can switch each of them off.
 * What is really in a file is checked later, and never here.
 *
 * <p>T-7, open: which kinds real exports have. Another one needs a line here, a setting, and a
 * check that knows its content.
 */
public enum FileKind {
  PDF(Setting.ACCEPT_PDF, "pdf"),
  PNG(Setting.ACCEPT_PNG, "png"),
  JPG(Setting.ACCEPT_JPG, "jpg", "jpeg"),
  TIFF(Setting.ACCEPT_TIFF, "tif", "tiff"),
  XML(Setting.ACCEPT_XML, "xml"),
  ZIP(Setting.ACCEPT_ZIP, "zip");

  private static final int YES = 1;

  private final Setting setting;
  private final List<String> endings;

  FileKind(Setting setting, String... endings) {
    this.setting = setting;
    this.endings = List.of(endings);
  }

  /** In small letters, without the dot. */
  public List<String> endings() {
    return endings;
  }

  /** What the last end of a name says, whatever stands before it. */
  static Optional<FileKind> of(String name) {
    var dot = name.lastIndexOf('.');
    // A name that is nothing but an ending says nothing about the file.
    if (dot < 1) {
      return Optional.empty();
    }
    var ending = name.substring(dot + 1).toLowerCase(Locale.ROOT);
    return Stream.of(values()).filter(kind -> kind.endings.contains(ending)).findFirst();
  }

  boolean isAccepted(Connection connection) throws SQLException {
    return SettingValues.choice(connection, setting) == YES;
  }
}
