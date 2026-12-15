package com.bookshelf.domain.model;

import java.util.UUID;

/** A known series book as shown to clients. */
public class SeriesBookView {
    public UUID id;
    public String series;
    public double number;
    public String title;
    public String releaseDate;
    public String releaseNote;
    public String url;
    public String coverUrl;
    public boolean hasCover;
    public boolean upcoming;
    public boolean owned;
}
