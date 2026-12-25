package com.filesacross.transfers.requests;

/** Why a Request ended. It is always stored, because it decides whether it can be opened again. */
public enum ClosedReason {
  WITHDRAWN,
  EXPIRED,
  NOT_OUR_PATIENT,
  NOT_SIGNED,
  NOT_SENT_IN_TIME,
  CLOSED_BY_STAFF
}
