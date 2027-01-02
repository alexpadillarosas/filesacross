package com.filesacross.transfers.requests;

import com.filesacross.core.access.LinkVisits;
import com.filesacross.core.access.UploadLinks;
import com.filesacross.core.access.UploadLinks.Link;
import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.ReleasedFiles;
import com.filesacross.core.practices.PracticeStates;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Whether the practice has what was sent with an Upload Link. The link has ended with that, so
 * nothing opens it any more. One that goes on for a missing file ends when nothing is missing. Only
 * a browser that had it open after the code hears this, until the time of its visit is over, and
 * asking doesn't make that longer. Everybody else hears nothing, and not why.
 */
@ApplicationScoped
public class ReleaseNews {

  /** For the log. */
  private static final String WHAT = "The question whether files were released";

  private final Transactions transactions;
  private final UploadLinks links;
  private final LinkVisits visits;

  public ReleaseNews(Transactions transactions, UploadLinks links, LinkVisits visits) {
    this.transactions = transactions;
    this.links = links;
    this.visits = visits;
  }

  /**
   * @param files their IDs, which only the page that sent them can name
   * @param leftOut why each file is missing that its sender left out, as the receipt and the
   *     practice's page count them. The page of this browser needn't know of all of them. After an
   *     addition of which something was left out again, everything that is missing
   * @param ending what came of a link that was for missing files, or null for every other one
   * @param sentTo the address of the Request, whose mailbox this browser proved that it can read
   */
  public record News(
      Instant at, List<UUID> files, List<RefusedWhy> leftOut, AddingEnding ending, String sentTo) {

    /** Without the address. */
    @Override
    public String toString() {
      return "News of a release";
    }
  }

  /** What a visit of a link that ended by a release can still be used for. */
  record Visited(UUID request, ReleaseRows.Released released) {}

  /**
   * @param visiting the token of the browser for this link, or null
   */
  public Optional<News> find(UUID grant, String visiting) {
    return visiting == null
        ? Optional.empty()
        : UploadLinks.scopeOf(transactions, grant).flatMap(scope -> find(scope, grant, visiting));
  }

  private Optional<News> find(PracticeScope scope, UUID grant, String visiting) {
    return LimitedTime.run(
        transactions,
        scope,
        WHAT,
        connection -> {
          var visited = visited(connection, grant, visiting);
          if (visited.isEmpty()) {
            return Optional.empty();
          }
          var request = visited.get().request();
          var released = visited.get().released();
          var link = links.find(connection, grant).orElseThrow();
          var ended = link.isForAdding() ? MissingFiles.endOf(connection, request, link) : null;
          return Optional.of(
              new News(
                  released.at(),
                  ReleasedFiles.of(connection, released.delivery()),
                  ended == null ? released.leftOut() : ended.leftOut(),
                  ended == null ? null : ended.ending(),
                  RequestRows.sentToOf(connection, request)));
        });
  }

  /** Nothing while the practice is suspended, when every visit ends and every page is silent. */
  Optional<Visited> visited(Connection connection, UUID grant, String visiting)
      throws SQLException {
    var link = links.find(connection, grant);
    if (link.isEmpty()
        || isForMissingFiles(link.get())
        || PracticeStates.current(connection).suspended()) {
      return Optional.empty();
    }
    var request = link.get().subject();
    var released = releasedWith(connection, links, link.get());
    return released.isPresent()
            && visits
                .endOf(connection, grant, visiting, RequestRows.markOf(connection, request))
                .isPresent()
        ? Optional.of(new Visited(request, released.get()))
        : Optional.empty();
  }

  /**
   * Such a link goes on, and what it allows is a list of its own ({@link MissingFiles}). The page
   * hears there that the files arrived, without the ID of any.
   */
  private static boolean isForMissingFiles(Link link) {
    return link.isForAdding() && !link.isEnded();
  }

  /** Whether this link ended because the practice got what was sent with it. */
  static boolean isReleased(Connection connection, UploadLinks links, Link link)
      throws SQLException {
    return releasedWith(connection, links, link).isPresent();
  }

  private static Optional<ReleaseRows.Released> releasedWith(
      Connection connection, UploadLinks links, Link link) throws SQLException {
    // Whoever got a later link can be somebody else.
    return links
            .newest(connection, link.subject())
            .filter(newest -> newest.id().equals(link.id()))
            .isPresent()
        ? ReleaseRows.released(connection, link.subject())
            .filter(released -> !released.sentAt().isBefore(link.madeAt()))
        : Optional.empty();
  }
}
