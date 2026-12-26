package com.filesacross.core.jobs;

import com.filesacross.core.database.PracticeScope;
import java.time.Instant;

/**
 * What a module does by itself for one practice when a time is over. Only the module knows what
 * that is (AD-1), and {@link CleanUp} calls it once an hour. It finds in the database what is due,
 * looks at it again in the transaction that changes it (AD-10), and is safe to repeat.
 */
public interface TimedWork {

  /**
   * @param end from then on, nothing more is begun. The rest stays due
   */
  void run(PracticeScope practice, Instant end);
}
