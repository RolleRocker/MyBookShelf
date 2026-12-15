package com.bookshelf.domain.port.out;

import java.util.UUID;

/** Fetches a known book's cover from its URL in the background and stores it. */
public interface SeriesBookCoverLoader {
    /** True when the URL can ever be downloaded (https and an allowed host). */
    boolean accepts(String coverUrl);

    void loadCoverAsync(UUID seriesBookId, String coverUrl);
}
