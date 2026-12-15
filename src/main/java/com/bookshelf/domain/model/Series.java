package com.bookshelf.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;

/** Stored, user-maintained facts about a series. Which books belong to it is derived from the books. */
public class Series {
    private String name;
    private String latestReleased;
    private String upcoming;
    private String notes;
    private LocalDate checkedAt;
    private Instant updatedAt;

    public Series(String name) {
        this.name = name;
    }

    /** Series identity: case and surrounding whitespace do not matter. */
    public static String key(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getLatestReleased() { return latestReleased; }
    public void setLatestReleased(String latestReleased) { this.latestReleased = latestReleased; }

    public String getUpcoming() { return upcoming; }
    public void setUpcoming(String upcoming) { this.upcoming = upcoming; }

    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }

    public LocalDate getCheckedAt() { return checkedAt; }
    public void setCheckedAt(LocalDate checkedAt) { this.checkedAt = checkedAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
