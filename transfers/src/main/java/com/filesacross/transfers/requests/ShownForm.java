package com.filesacross.transfers.requests;

/**
 * The form as the visitor sees it.
 *
 * @param version of the SigningPack that was read
 * @param canSign false when somebody else signs for the Patient, which can't be done here yet
 */
public record ShownForm(int version, FormText text, boolean canSign) {}
