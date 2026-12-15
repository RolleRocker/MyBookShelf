package com.bookshelf.domain.port.out;

import com.bookshelf.domain.model.Series;

import java.util.List;
import java.util.Optional;

public interface SeriesRepository {
    List<Series> findAll();
    /** Looks up by {@link Series#key(String)}, so case and surrounding whitespace do not matter. */
    Optional<Series> findByName(String name);
    /** Inserts or replaces the row with the same key. */
    Series upsert(Series series);
    boolean delete(String name);
}
