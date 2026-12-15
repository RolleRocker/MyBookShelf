package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.model.SeriesBook;
import com.bookshelf.domain.port.out.SeriesBookRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class InMemorySeriesBookRepository implements SeriesBookRepository {

    private final ConcurrentHashMap<UUID, SeriesBook> store = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, byte[]> covers = new ConcurrentHashMap<>();

    @Override
    public List<SeriesBook> findAll() {
        List<SeriesBook> all = new ArrayList<>(store.values());
        all.sort(Comparator.comparing(SeriesBook::seriesKey).thenComparingDouble(SeriesBook::getNumber));
        return all;
    }

    @Override
    public List<SeriesBook> findBySeries(String name) {
        if (name == null) return List.of();
        String key = Series.key(name);
        List<SeriesBook> result = new ArrayList<>();
        for (SeriesBook b : store.values()) if (b.seriesKey().equals(key)) result.add(b);
        result.sort(Comparator.comparingDouble(SeriesBook::getNumber));
        return result;
    }

    @Override
    public Optional<SeriesBook> findById(UUID id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public Optional<SeriesBook> findBySeriesAndNumber(String name, double number) {
        return findBySeries(name).stream().filter(b -> b.getNumber() == number).findFirst();
    }

    @Override
    public synchronized SeriesBook save(SeriesBook b) {
        Instant now = Instant.now();
        if (b.getId() == null) {
            if (findBySeriesAndNumber(b.getSeriesName(), b.getNumber()).isPresent()) {
                throw new IllegalStateException("Duplicate series number");
            }
            b.setId(UUID.randomUUID());
            b.setCreatedAt(now);
        }
        b.setUpdatedAt(now);
        store.put(b.getId(), b);
        return b;
    }

    @Override
    public boolean delete(UUID id) {
        covers.remove(id);
        return store.remove(id) != null;
    }

    @Override
    public Optional<byte[]> findCover(UUID id) {
        return Optional.ofNullable(covers.get(id));
    }

    @Override
    public void saveCover(UUID id, byte[] data) {
        SeriesBook b = store.get(id);
        if (b == null) return;
        if (data == null) covers.remove(id);
        else covers.put(id, data);
        b.setHasCover(data != null);
    }

    @Override
    public synchronized void renameSeries(String oldName, String newName) {
        String oldKey = Series.key(oldName);
        boolean sameKey = oldKey.equals(Series.key(newName));
        for (SeriesBook b : findBySeries(oldName)) {
            if (!sameKey && findBySeriesAndNumber(newName, b.getNumber()).isPresent()) {
                store.remove(b.getId());
                covers.remove(b.getId());
            } else {
                b.setSeriesName(newName);
            }
        }
    }
}
