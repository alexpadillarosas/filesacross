package com.filesacross.server.architecture.broken.core;

import com.filesacross.server.architecture.broken.server.BrokenServer;
import com.filesacross.server.architecture.broken.transfers.BrokenTransfers;

/** Breaks AD-1 on purpose: core may not know the other modules. */
public class BrokenCore {
  BrokenTransfers transfers;
  BrokenServer server;
}
