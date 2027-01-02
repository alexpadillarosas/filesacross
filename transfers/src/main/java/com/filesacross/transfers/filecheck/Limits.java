package com.filesacross.transfers.filecheck;

import java.util.Set;

/**
 * What may come out of one file, over everything in it together. Nothing that the file itself says
 * about it is believed.
 *
 * @param bytes unpacked
 * @param files inside it
 * @param levels of ZIPs in ZIPs, the outer one included, and as many again of files that are
 *     attached to attached ones
 * @param accepted the kinds that can be inside
 * @param dots of a picture, because whoever draws it needs memory for each of them
 */
record Limits(long bytes, int files, int levels, Set<Kind> accepted, long dots) {}
