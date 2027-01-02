package com.filesacross.transfers.requests;

import com.filesacross.transfers.directory.DirectoryEntry;
import java.util.List;

/**
 * Everything that the form is about. What only the practice may see, such as the appointment, is
 * never in here.
 *
 * @param practice the name of the New Practice that was checked last, whatever it calls itself now
 * @param phone as above, the number to call
 * @param oldPractices those that are asked
 * @param who signs it, as the form says it too
 * @param isUnder18 whether the Patient is, on this day at the practice
 */
public record FormFacts(
    PatientDetails patient,
    String practice,
    String phone,
    List<DirectoryEntry> oldPractices,
    WhoSigns who,
    boolean isUnder18) {}
