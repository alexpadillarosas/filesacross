package com.filesacross.transfers.requests;

import java.util.List;

/**
 * Every open Request of a practice, in the order of the list, and the mark that stands for them.
 * When there are too many, none is here, and the mark has no value.
 */
public record OpenRequestsNow(List<ListedRequest> requests, OpenMark mark) {}
