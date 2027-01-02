package com.filesacross.server.architecture.broken.transfers.requests;

/** Named like the only one that may delete a Request. Even that one may do nothing else to it. */
public class Disposal {

  String allowed() {
    return "DELETE FROM transfers.request WHERE id = ?";
  }

  String several() {
    return "DELETE FROM transfers.request WHERE pack_id = ?";
  }
}
