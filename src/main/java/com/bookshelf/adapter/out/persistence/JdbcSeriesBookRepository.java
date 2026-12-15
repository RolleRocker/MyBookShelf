package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.model.SeriesBook;
import com.bookshelf.domain.port.out.SeriesBookRepository;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

public class JdbcSeriesBookRepository implements SeriesBookRepository {

    private static final String COLS =
        "id, series_name, number, title, release_date, release_note, url, cover_url, "
            + "cover_data IS NOT NULL AS has_cover, created_at, updated_at";

    private final DataSource dataSource;

    public JdbcSeriesBookRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public List<SeriesBook> findAll() {
        return query("SELECT " + COLS + " FROM series_book ORDER BY series_key, number", null, null);
    }

    @Override
    public List<SeriesBook> findBySeries(String name) {
        if (name == null) return List.of();
        return query("SELECT " + COLS + " FROM series_book WHERE series_key = ? ORDER BY number", Series.key(name), null);
    }

    @Override
    public Optional<SeriesBook> findById(UUID id) {
        return query("SELECT " + COLS + " FROM series_book WHERE id = ?", null, id).stream().findFirst();
    }

    @Override
    public Optional<SeriesBook> findBySeriesAndNumber(String name, double number) {
        if (name == null) return Optional.empty();
        String sql = "SELECT " + COLS + " FROM series_book WHERE series_key = ? AND number = ?";
        try (Connection conn = dataSource.getConnection(); PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, Series.key(name));
            stmt.setBigDecimal(2, java.math.BigDecimal.valueOf(number));
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find series book", e);
        }
    }

    private List<SeriesBook> query(String sql, String key, UUID id) {
        try (Connection conn = dataSource.getConnection(); PreparedStatement stmt = conn.prepareStatement(sql)) {
            if (key != null) stmt.setString(1, key);
            if (id != null) stmt.setObject(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                List<SeriesBook> result = new ArrayList<>();
                while (rs.next()) result.add(mapRow(rs));
                return result;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to query series books", e);
        }
    }

    @Override
    public SeriesBook save(SeriesBook b) {
        boolean insert = b.getId() == null;
        String sql = insert
            ? """
              INSERT INTO series_book (id, series_key, series_name, number, title, release_date,
                                       release_note, url, cover_url)
              VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
              RETURNING created_at, updated_at
              """
            : """
              UPDATE series_book SET series_key = ?, series_name = ?, number = ?, title = ?,
                  release_date = ?, release_note = ?, url = ?, cover_url = ?, updated_at = NOW()
              WHERE id = ?
              RETURNING created_at, updated_at
              """;
        UUID id = insert ? UUID.randomUUID() : b.getId();
        try (Connection conn = dataSource.getConnection(); PreparedStatement stmt = conn.prepareStatement(sql)) {
            int i = 1;
            if (insert) stmt.setObject(i++, id);
            stmt.setString(i++, b.seriesKey());
            stmt.setString(i++, b.getSeriesName());
            stmt.setBigDecimal(i++, java.math.BigDecimal.valueOf(b.getNumber()));
            stmt.setString(i++, b.getTitle());
            if (b.getReleaseDate() == null) stmt.setNull(i++, Types.DATE);
            else stmt.setDate(i++, Date.valueOf(b.getReleaseDate()));
            stmt.setString(i++, b.getReleaseNote());
            stmt.setString(i++, b.getUrl());
            stmt.setString(i++, b.getCoverUrl());
            if (!insert) stmt.setObject(i, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    b.setCreatedAt(toInstant(rs.getTimestamp(1)));
                    b.setUpdatedAt(toInstant(rs.getTimestamp(2)));
                }
            }
            b.setId(id);
            return b;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to save series book", e);
        }
    }

    @Override
    public boolean delete(UUID id) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("DELETE FROM series_book WHERE id = ?")) {
            stmt.setObject(1, id);
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to delete series book", e);
        }
    }

    @Override
    public Optional<byte[]> findCover(UUID id) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT cover_data FROM series_book WHERE id = ?")) {
            stmt.setObject(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getBytes(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to read series book cover", e);
        }
    }

    @Override
    public void saveCover(UUID id, byte[] data) {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("UPDATE series_book SET cover_data = ? WHERE id = ?")) {
            if (data == null) stmt.setNull(1, Types.BINARY);
            else stmt.setBytes(1, data);
            stmt.setObject(2, id);
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to save series book cover", e);
        }
    }

    @Override
    public void renameSeries(String oldName, String newName) {
        String oldKey = Series.key(oldName);
        String newKey = Series.key(newName);
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if (!oldKey.equals(newKey)) {
                    try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM series_book o WHERE o.series_key = ? AND EXISTS "
                            + "(SELECT 1 FROM series_book n WHERE n.series_key = ? AND n.number = o.number)")) {
                        del.setString(1, oldKey);
                        del.setString(2, newKey);
                        del.executeUpdate();
                    }
                }
                try (PreparedStatement upd = conn.prepareStatement(
                    "UPDATE series_book SET series_key = ?, series_name = ? WHERE series_key = ?")) {
                    upd.setString(1, newKey);
                    upd.setString(2, newName);
                    upd.setString(3, oldKey);
                    upd.executeUpdate();
                }
                conn.commit();
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to rename series books", e);
        }
    }

    private static Instant toInstant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private SeriesBook mapRow(ResultSet rs) throws SQLException {
        SeriesBook b = new SeriesBook();
        b.setId(rs.getObject("id", UUID.class));
        b.setSeriesName(rs.getString("series_name"));
        b.setNumber(rs.getBigDecimal("number").doubleValue());
        b.setTitle(rs.getString("title"));
        Date d = rs.getDate("release_date");
        b.setReleaseDate(d == null ? null : d.toLocalDate());
        b.setReleaseNote(rs.getString("release_note"));
        b.setUrl(rs.getString("url"));
        b.setCoverUrl(rs.getString("cover_url"));
        b.setHasCover(rs.getBoolean("has_cover"));
        b.setCreatedAt(toInstant(rs.getTimestamp("created_at")));
        b.setUpdatedAt(toInstant(rs.getTimestamp("updated_at")));
        return b;
    }
}
