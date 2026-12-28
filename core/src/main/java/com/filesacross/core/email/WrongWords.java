package com.filesacross.core.email;

/**
 * One thing that must be corrected in words that somebody wants for an email.
 *
 * @param part where it is. Null when it is missing everywhere
 * @param what the field, the sentence or the word, or null
 */
public record WrongWords(WordsProblem problem, EmailPart part, String what) {}
