package com.filesacross.server.architecture.broken.transfers;

import com.filesacross.server.architecture.broken.server.BrokenServer;
import com.filesacross.server.architecture.broken.transfers.filecheck.BrokenCheck;

/**
 * Breaks AD-1 on purpose: transfers may not know the server. And it looks into unchecked files
 * itself.
 */
public class BrokenTransfers {
  BrokenServer server;
  BrokenCheck check;
}
