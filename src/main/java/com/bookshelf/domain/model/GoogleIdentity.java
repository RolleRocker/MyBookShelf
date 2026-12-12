package com.bookshelf.domain.model;

/**
 * A verified Google account. {@code email} is null unless Google marked it verified.
 *
 * @param sub Google's stable account id
 */
public record GoogleIdentity(String sub, String email, String name) {}
