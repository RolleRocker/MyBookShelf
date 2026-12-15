package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.port.out.SeriesRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class InMemorySeriesRepository implements SeriesRepository {

    private final ConcurrentHashMap<String, Series> store = new ConcurrentHashMap<>();

    @Override
    public List<Series> findAll() {
        return new ArrayList<>(store.values());
    }

    @Override
    public Optional<Series> findByName(String name) {
        return Optional.ofNullable(store.get(Series.key(name)));
    }

    @Override
    public Series upsert(Series series) {
        store.put(Series.key(series.getName()), series);
        return series;
    }

    @Override
    public boolean delete(String name) {
        return store.remove(Series.key(name)) != null;
    }
}
