package com.filesacross.server.architecture.broken.server;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.quarkus.vertx.web.invented.InventedRoute;
import io.quarkus.websockets.invented.InventedSocket;
import io.vertx.ext.web.Router;
import jakarta.servlet.invented.InventedServlet;
import jakarta.websocket.invented.InventedOldSocket;

/** Answers requests on purpose without the gate. */
public class BrokenEndpoints {

  InventedRoute route;
  InventedServlet servlet;
  InventedOldSocket oldSocket;
  InventedSocket socket;

  void routes(Router router) {}

  void filters(Filters filters) {}
}
