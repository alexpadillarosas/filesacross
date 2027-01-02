package com.filesacross.transfers.requests;

/**
 * What Staff said when they closed a Request.
 *
 * @param note their own words, only for {@link CloseChoice#OTHER}, or else null. It is in no
 *     History, email or log
 */
public record StaffClosing(CloseChoice choice, String note) {}
