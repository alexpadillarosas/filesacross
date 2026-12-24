import java.nio.file.Files;
import java.nio.file.Path;

/** Takes the place of a server that doesn't work. The file BROKEN beside it says in which way. */
class Broken {
  public static void main(String[] arguments) throws Exception {
    var how = Files.readString(Path.of("BROKEN")).strip();
    var migrates = arguments.length == 1;
    if (how.equals("migration") || (how.equals("crash") && !migrates)) {
      System.exit(1);
    }
    if (!migrates) {
      Thread.sleep(Long.MAX_VALUE); // "silent": it runs, but never answers
    }
  }
}
