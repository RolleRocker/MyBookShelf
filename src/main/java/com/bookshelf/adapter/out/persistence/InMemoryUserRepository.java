package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.exception.DuplicateUserException;
import com.bookshelf.domain.model.User;
import com.bookshelf.domain.port.out.UserRepository;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryUserRepository implements UserRepository {

    private final ConcurrentHashMap<UUID, User> store = new ConcurrentHashMap<>();

    @Override
    public Optional<User> findById(UUID id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public Optional<User> findByUsername(String username) {
        return store.values().stream()
            .filter(u -> u.getUsername().equals(username))
            .findFirst();
    }

    @Override
    public Optional<User> findByGoogleId(String googleId) {
        if (googleId == null) return Optional.empty();
        return store.values().stream()
            .filter(u -> googleId.equals(u.getGoogleId()))
            .findFirst();
    }

    @Override
    public synchronized User save(User user) {
        // Same uniqueness rules as the database (username, google_id)
        if (findByUsername(user.getUsername()).isPresent()
                || (user.getGoogleId() != null && findByGoogleId(user.getGoogleId()).isPresent())) {
            throw new DuplicateUserException("Username already exists: " + user.getUsername());
        }
        store.put(user.getId(), user);
        return user;
    }

    @Override
    public void update(User user) {
        store.put(user.getId(), user);
    }

    @Override
    public long count() {
        return store.size();
    }
}
