package com.bookshelf.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** A book known to exist (out or announced) in a series, whether or not the user owns it. */
public class SeriesBook {
    private UUID id;
    private String seriesName;
    private double number;
    private String title;
    private LocalDate releaseDate;
    private String releaseNote;
    private String url;
    private String coverUrl;
    private boolean hasCover;
    private Instant createdAt;
    private Instant updatedAt;

    public String seriesKey() { return Series.key(seriesName); }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public String getSeriesName() { return seriesName; }
    public void setSeriesName(String seriesName) { this.seriesName = seriesName; }

    public double getNumber() { return number; }
    public void setNumber(double number) { this.number = number; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public LocalDate getReleaseDate() { return releaseDate; }
    public void setReleaseDate(LocalDate releaseDate) { this.releaseDate = releaseDate; }

    public String getReleaseNote() { return releaseNote; }
    public void setReleaseNote(String releaseNote) { this.releaseNote = releaseNote; }

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }

    public String getCoverUrl() { return coverUrl; }
    public void setCoverUrl(String coverUrl) { this.coverUrl = coverUrl; }

    public boolean isHasCover() { return hasCover; }
    public void setHasCover(boolean hasCover) { this.hasCover = hasCover; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
