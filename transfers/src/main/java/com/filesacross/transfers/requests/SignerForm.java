package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.DirectoryEntry;
import java.util.List;

/**
 * Everything that the form says about one Patient, for whoever will sign it. What only the practice
 * may see, such as the appointment, is never in here.
 *
 * @param version of the SigningPack that was read
 * @param practice the name of the New Practice that was checked last, whatever it calls itself now
 * @param phone as above, the number to call
 * @param oldPractices those that are still asked for
 */
public record SignerForm(
    int version,
    PatientDetails patient,
    String practice,
    String phone,
    List<DirectoryEntry> oldPractices) {}
