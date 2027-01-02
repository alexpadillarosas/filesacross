package com.filesacross.transfers.requests;

import java.time.LocalDate;
import java.util.List;

/**
 * Everything that waits for one person, in the order in which to do it, and the mark that stands
 * for it. The mark always has a value, however many Requests are open.
 *
 * @param today at the practice, so that a page can say "tomorrow" without a clock of its own
 */
public record TasksNow(List<Task> tasks, LocalDate today, OpenMark mark) {}
