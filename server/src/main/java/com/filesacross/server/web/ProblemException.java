package com.filesacross.server.web;

/** Ends a request with one of the stable error codes. */
public class ProblemException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final ProblemCode problem;

  public ProblemException(ProblemCode problem) {
    super(problem.code(), null, false, false);
    this.problem = problem;
  }

  /** The body of a request, which must not be missing. */
  public static <T> T unlessPresent(T body) {
    if (body == null) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    return body;
  }

  ProblemCode problem() {
    return problem;
  }
}
