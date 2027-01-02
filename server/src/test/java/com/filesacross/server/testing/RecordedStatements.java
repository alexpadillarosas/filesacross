package com.filesacross.server.testing;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;
import java.util.function.BiFunction;
import javax.sql.DataSource;

/** The same database, and what was asked of it in which order, without the values. */
public final class RecordedStatements {

  private RecordedStatements() {}

  /**
   * @param statements gets each one that is prepared
   */
  public static DataSource in(DataSource source, List<String> statements) {
    return wrapping(
        DataSource.class,
        source,
        (call, result) ->
            result instanceof Connection connection
                ? wrapping(
                    Connection.class,
                    connection,
                    (asked, answer) -> {
                      if (asked.startsWith("prepareStatement ")) {
                        statements.add(asked);
                      }
                      return answer;
                    })
                : result);
  }

  private static <T> T wrapping(Class<T> type, T real, BiFunction<String, Object, Object> after) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (_, method, arguments) -> {
              try {
                var first = arguments == null || arguments.length == 0 ? "" : arguments[0];
                return after.apply(method.getName() + " " + first, method.invoke(real, arguments));
              } catch (InvocationTargetException e) {
                throw e.getCause();
              }
            }));
  }
}
