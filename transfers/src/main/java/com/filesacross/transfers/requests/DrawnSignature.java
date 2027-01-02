package com.filesacross.transfers.requests;

import java.util.List;
import java.util.Objects;

/**
 * A signature as somebody drew it: lines from point to point, in a field of a fixed size. Only
 * whole numbers get in here, and whatever is shown or stored is made anew from them.
 *
 * @param strokes each one is x, y, x, y and so on, from where the pen came down to where it left
 */
public record DrawnSignature(List<List<Integer>> strokes) {

  public static final int WIDTH = 1000;
  public static final int HEIGHT = 400;

  /** Far more than any signature needs. The page stops before it. */
  public static final int MOST_STROKES = 200;

  public static final int MOST_POINTS = 5000;

  /**
   * All lines together are at least so long. A dot isn't a signature, nor is a slip of the hand.
   */
  static final int SHORTEST = WIDTH / 10;

  /**
   * @throws IllegalArgumentException for something that our own page never sends
   */
  public DrawnSignature {
    if (strokes.size() > MOST_STROKES
        || strokes.stream().anyMatch(Objects::isNull)
        || strokes.stream().mapToLong(List::size).sum() > 2L * MOST_POINTS) {
      throw new IllegalArgumentException("This is no drawing of ours");
    }
    for (var stroke : strokes) {
      if (stroke.isEmpty() || stroke.size() % 2 != 0) {
        throw new IllegalArgumentException("A line needs points");
      }
      for (var place = 0; place < stroke.size(); place++) {
        var number = stroke.get(place);
        if (number == null || number < 0 || number > (place % 2 == 0 ? WIDTH : HEIGHT)) {
          throw new IllegalArgumentException("A point is outside the field");
        }
      }
    }
    strokes = strokes.stream().map(List::copyOf).toList();
  }

  boolean isDrawn() {
    var length = 0.0;
    for (var stroke : strokes) {
      for (var place = 2; place < stroke.size(); place += 2) {
        length +=
            Math.hypot(
                stroke.get(place) - stroke.get(place - 2),
                stroke.get(place + 1) - stroke.get(place - 1));
      }
    }
    return length >= SHORTEST;
  }

  /** For the "d" of a path in SVG. */
  String path() {
    var path = new StringBuilder();
    for (var stroke : strokes) {
      path.append('M').append((int) stroke.get(0)).append(' ').append((int) stroke.get(1));
      if (stroke.size() == 2) {
        // A dot, which only shows when it is a line.
        path.append("l0 0");
      }
      for (var place = 2; place < stroke.size(); place += 2) {
        path.append('L')
            .append((int) stroke.get(place))
            .append(' ')
            .append((int) stroke.get(place + 1));
      }
    }
    return path.toString();
  }
}
