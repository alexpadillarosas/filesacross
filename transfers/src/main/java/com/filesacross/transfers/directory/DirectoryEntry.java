package com.filesacross.transfers.directory;

import com.filesacross.core.details.AustralianState;
import java.util.UUID;

/**
 * An Old Practice, as every practice sees it. Nothing here may say who added it or when.
 *
 * @param phone as it is dialled within Australia
 * @param listing the public web page that shows the phone number
 */
public record DirectoryEntry(
    UUID id, String name, String suburb, AustralianState state, String phone, String listing) {}
