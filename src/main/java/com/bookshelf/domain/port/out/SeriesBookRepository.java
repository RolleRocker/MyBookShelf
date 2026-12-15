package com.bookshelf.domain.port.out;

import com.bookshelf.domain.model.SeriesBook;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SeriesBookRepository {
    List<SeriesBook> findAll();

    /** Matches the series by key (case/whitespace-insensitive), ordered by number. */
    List<SeriesBook> findBySeries(String name);

    Optional<SeriesBook> findById(UUID id);

    Optional<SeriesBook> findBySeriesAndNumber(String name, double number);

    /** Inserts when id is null (sets id and createdAt), otherwise updates. */
    SeriesBook save(SeriesBook b);

    boolean delete(UUID id);

    Optional<byte[]> findCover(UUID id);

    /** Null clears the cover. Keeps hasCover in step. */
    void saveCover(UUID id, byte[] data);

    /**
     * Rows of the old key whose number already exists under the new key are deleted; the rest move to
     * the new key with seriesName = newName. Same key (case change): only seriesName is updated.
     */
    void renameSeries(String oldName, String newName);
}
