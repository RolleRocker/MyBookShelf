package com.bookshelf.domain.port.out;

import java.util.UUID;

/** Fetches a known book's cover from its URL in the background and stores it. */
public interface SeriesBookCoverLoader {
    void loadCoverAsync(UUID seriesBookId, String coverUrl);
}
