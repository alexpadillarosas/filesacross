package com.filesacross.core.pages;

/**
 * Whether this server has public pages at all. It comes from the environment and is no setting of
 * the Super Admin: in production it stays closed until the whole form behind the page exists.
 */
@FunctionalInterface
public interface PublicPagesSwitch {

  boolean isOpen();
}
