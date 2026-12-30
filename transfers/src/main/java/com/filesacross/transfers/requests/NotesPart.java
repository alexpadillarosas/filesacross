package com.filesacross.transfers.requests;

import java.util.List;

/**
 * Some of the notes on a Request.
 *
 * @param notes the newest first
 * @param hasMore whether there are older ones
 */
public record NotesPart(List<Note> notes, boolean hasMore) {}
