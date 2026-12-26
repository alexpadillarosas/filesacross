package com.filesacross.transfers.requests;

/**
 * The form as the visitor sees it.
 *
 * @param version of the SigningPack that was read
 * @param basis another one whenever something changed that isn't typed on the form itself
 * @param patient whose records it is about
 * @param born as people write it
 * @param isForSomeoneElse whether somebody else signs for the Patient
 * @param text null until whoever signs for the Patient has said who that is
 */
public record ShownForm(
    int version,
    String basis,
    String patient,
    String born,
    boolean isForSomeoneElse,
    FormText text) {}
