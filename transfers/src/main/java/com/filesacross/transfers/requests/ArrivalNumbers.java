package com.filesacross.transfers.requests;

import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * How many Records of a practice arrived another way, for the Super Admin (SM-1). A function of the
 * database counts them, and says nothing about which Requests they were: see V4.
 */
@ApplicationScoped
public class ArrivalNumbers {

  private final Transactions transactions;

  public ArrivalNumbers(Transactions transactions) {
    this.transactions = transactions;
  }

  /**
   * Each Request that still exists counts once, with its last route, also when more files came
   * later by upload. One that only a later release knows counts as {@link Route#OTHER}.
   *
   * @return every route, also with 0. All are 0 when there is no such practice
   */
  public Map<Route, Long> of(UUID practice) {
    return transactions.run(
        PracticeScope.PLATFORM,
        connection -> {
          var numbers = new EnumMap<Route, Long>(Route.class);
          for (var route : Route.values()) {
            numbers.put(route, 0L);
          }
          try (var question =
              connection.prepareStatement(
                  "SELECT found_route, found_count FROM transfers.count_arrivals(?)")) {
            question.setObject(1, practice);
            try (var answer = question.executeQuery()) {
              while (answer.next()) {
                var route = Known.of(Route.class, answer.getString(1));
                numbers.merge(route == null ? Route.OTHER : route, answer.getLong(2), Long::sum);
              }
            }
          }
          return numbers;
        });
  }
}
