/**
 * The program that looks into one file that somebody sent, before anybody can get it (FR-17, AD-8).
 * It runs alone, with nothing but that file: no network, no key, no setting and no database. So it
 * uses only the JDK and PDFBox, and nothing else of this product uses it. What it says is one line,
 * and the server doesn't trust it.
 */
package com.filesacross.transfers.filecheck;
