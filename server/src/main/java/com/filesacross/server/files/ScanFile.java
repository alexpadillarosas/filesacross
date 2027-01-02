package com.filesacross.server.files;

import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.ScanStore.Content;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Passes a scan on to a browser, in pieces, so that it is never whole in memory. No browser may
 * show it at our own address: it is always an attachment without a kind of its own.
 */
public final class ScanFile {

  private static final int PIECE = 64 * 1024;

  private ScanFile() {}

  public static Response of(String reference, FileKind kind, Content content) {
    return Response.ok((StreamingOutput) out -> send(content, out))
        .type(MediaType.APPLICATION_OCTET_STREAM)
        .header(HttpHeaders.CONTENT_LENGTH, content.size())
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"%s-form.%s\"".formatted(reference, kind.endings().getFirst()))
        .build();
  }

  private static void send(Content content, OutputStream out) throws IOException {
    try (content) {
      var stream = content.stream();
      var piece = new byte[PIECE];
      var left = content.size();
      while (left > 0) {
        var read = stream.read(piece, 0, Math.min(piece.length, left));
        if (read < 0) {
          // The browser finds that bytes are missing, and never takes this for the whole file.
          throw new IOException("A scan broke off");
        }
        out.write(piece, 0, read);
        left -= read;
      }
    }
  }
}
