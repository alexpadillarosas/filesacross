package com.filesacross.core.gate;

import java.util.UUID;

/** Who wants to do something. */
public sealed interface Caller {

  /** Anyone who isn't signed in. */
  record Visitor() implements Caller {}

  /** A signed-in person. */
  record Person(UUID id, Role role) implements Caller {}

  /** The private command, which only an administrator of the server can run. */
  record ServerCommand() implements Caller {}
}
