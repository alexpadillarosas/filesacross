package com.filesacross.core.pages;

import java.util.List;

/**
 * Names of public bodies that no address of a practice may look like. Which ones those are depends
 * on the industry, so the product says it. As whole words, also written as several, all of them are
 * reserved.
 */
public interface PublicBodies {

  /** Reserved also inside a word, because hardly any other word has them. */
  List<String> insideWords();

  /** Reserved also where a word begins with them. Other words end like that. */
  List<String> atTheStartOfWords();

  /** Reserved only as whole words, because they are in many names of people. */
  List<String> wholeWords();
}
