import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Takes the place of a server that doesn't work. The file BROKEN beside it says in which way. */
class Broken {
  public static void main(String[] arguments) throws Exception {
    var how = Files.readString(Path.of("BROKEN")).strip();
    if (arguments.length == 1) {
      System.exit(how.equals("migration") ? 1 : 0);
    }
    switch (how) {
      case "crash" -> System.exit(1);
      case "wrong-version" -> answer("1.0.0-" + "f".repeat(40), "");
      case "staff-only" -> answer(System.getenv("FILESACROSS_VERSION"), "/api/visitor/");
      default -> Thread.sleep(Long.MAX_VALUE); // "silent": it runs, but never answers
    }
  }

  private static void answer(String version, String silentPath) throws Exception {
    var address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 18080);
    var server = HttpServer.create(address, 0);
    server.createContext(
        "/",
        exchange -> {
          var works =
              silentPath.isEmpty() || !exchange.getRequestURI().getPath().startsWith(silentPath);
          var body = "{\"status\":\"running\"}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("FilesAcross-Version", version);
          exchange.sendResponseHeaders(works ? 200 : 503, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
  }
}
