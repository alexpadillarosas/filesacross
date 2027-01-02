package com.filesacross.transfers.requests;

import java.util.List;

/**
 * Everything that waits for one person, in the order in which to do it, and the mark that stands
 * for it. The mark always has a value, however many Requests are open.
 */
public record TasksNow(List<Task> tasks, OpenMark mark) {}
