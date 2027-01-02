package com.filesacross.transfers.requests;

/** Which receipt an email holds. The staff app has a sentence for each that never arrived. */
public enum ReceiptKind {
  /** For the Old Practice: the practice has what it sent. */
  SENDING,
  /** For the same: the practice confirmed that the files are the right ones. */
  DELIVERY,
  /** That one, for the practice itself. */
  DELIVERY_COPY
}
