package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles.Limits;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.Upload;
import java.time.Instant;

/**
 * How far the scan of a form on paper is, for the page that attaches it. It says nothing about the
 * Patient.
 *
 * @param canAttach whether the Request waits for a signature, and its form can be signed as it is
 * @param file the one that waits, or null
 * @param isLate whether its checks take longer than usual
 * @param refused why the last one wasn't accepted, or null
 * @param keptUntil when it is deleted unless somebody confirms it, or null without one
 * @param wasLookedAt whether whoever asks has looked at it
 * @param limits what can be attached
 */
public record PaperScan(
    boolean canAttach,
    Upload.Shown file,
    boolean isLate,
    RefusedWhy refused,
    Instant keptUntil,
    boolean wasLookedAt,
    Limits limits) {}
