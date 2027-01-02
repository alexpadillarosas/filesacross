package com.filesacross.core.files;

import java.util.regex.Pattern;

/**
 * The name under which a browser saves one received file, such as 7KQ-4TX-2.pdf. It stands in the
 * address of the file, and from there it can get into the list of downloads of a browser and into a
 * log of the store. So nothing that somebody typed is ever in it: only the reference of the
 * request, numbers, and an ending of ours.
 *
 * <p>D-123, open: the name that the sender gave the file. Until then this is the careful way.
 */
public record SavedAs(String name) {

  /**
   * As in infra/server/bin/download-one. Every number has a name, so that no file closes a page.
   */
  private static final Pattern FORM =
      Pattern.compile("[A-Z0-9-]{1,20}(-round[0-9]{1,10})?-[0-9]{1,10}\\.[a-z]{3,4}");

  public SavedAs {
    if (!FORM.matcher(name).matches()) {
      throw new IllegalArgumentException("A file isn't saved under such a name");
    }
  }

  /**
   * @param reference of the request that it was sent for
   * @param round which time something was received for it, from 1 on. The first one isn't named
   * @param number of the file, from 1 on
   * @param typed the name that its sender gave it. Only what kind of file that says is used
   */
  public static SavedAs of(String reference, int round, int number, String typed) {
    return new SavedAs(
        "%s%s-%d.%s"
            .formatted(
                reference,
                round == 1 ? "" : "-round" + round,
                number,
                // Nothing else is ever accepted. If that changes, it can still be saved.
                FileKind.of(typed).map(kind -> kind.endings().getFirst()).orElse("bin")));
  }
}
