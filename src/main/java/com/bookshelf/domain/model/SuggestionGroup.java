package com.bookshelf.domain.model;

import java.util.List;
import java.util.UUID;

/** Unowned known books of one series, with header info taken from the user's own books. */
public class SuggestionGroup {
    public String series;
    public String author;
    public String statusText;
    public UUID coverBookId;
    public int outCount;
    public int upcomingCount;
    public List<SeriesBookView> books;
}
