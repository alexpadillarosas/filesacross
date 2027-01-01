package com.filesacross.server.architecture.broken.transfers.filecheck;

import com.filesacross.server.architecture.broken.transfers.BrokenTransfers;
import java.net.Socket;

/** Breaks the rule on purpose: the check of files knows other code, and a network. */
public class BrokenCheck {
  BrokenTransfers transfers;
  Socket socket;
}
