package com.filesacross.server.web;

/** Ends a request with one of the stable error codes. */
public class ProblemException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ProblemCode problem;

  public ProblemException(ProblemCode problem) {
    super(problem.code(), null, false, false);
    this.problem = problem;
  }

  ProblemCode problem() {
    return problem;
  }
}
