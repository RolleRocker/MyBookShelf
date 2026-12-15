package com.bookshelf.domain.model;

import java.util.List;
import java.util.UUID;

/** A series as shown on the overview page: its books plus the computed reading status. */
public class SeriesOverview {
    public record BookRef(UUID id, String title, Double seriesNumber, String readStatus, String format) {}

    public String name;
    public List<BookRef> books;
    public List<Double> finished;
    public List<Double> reading;
    public List<Double> notStarted;
    public List<Double> dnf;
    public List<Integer> missing;
    public int unnumbered;
    public String statusText;
    public boolean active;
    public String latestReleased;
    public String upcoming;
    public String notes;
    /** ISO date (YYYY-MM-DD) or null. */
    public String checkedAt;
}
