package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.port.out.SeriesRepository;
import java.sql.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

public class JdbcSeriesRepository implements SeriesRepository {

    private final DataSource dataSource;

    public JdbcSeriesRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public List<Series> findAll() {
        String sql = "SELECT * FROM series ORDER BY name_key";
        try (
            Connection conn = dataSource.getConnection();
            PreparedStatement stmt = conn.prepareStatement(sql);
            ResultSet rs = stmt.executeQuery()
        ) {
            List<Series> result = new ArrayList<>();
            while (rs.next()) result.add(mapRow(rs));
            return result;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find all series", e);
        }
    }

    @Override
    public Optional<Series> findByName(String name) {
        if (name == null) return Optional.empty();
        String sql = "SELECT * FROM series WHERE name_key = ?";
        try (
            Connection conn = dataSource.getConnection();
            PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, Series.key(name));
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find series by name", e);
        }
    }

    @Override
    public Series upsert(Series series) {
        String sql = """
            INSERT INTO series (name_key, name, latest_released, upcoming, checked_at, notes, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, NOW())
            ON CONFLICT (name_key) DO UPDATE SET
                name = EXCLUDED.name,
                latest_released = EXCLUDED.latest_released,
                upcoming = EXCLUDED.upcoming,
                checked_at = EXCLUDED.checked_at,
                notes = EXCLUDED.notes,
                updated_at = NOW()
            RETURNING updated_at
            """;
        try (
            Connection conn = dataSource.getConnection();
            PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, Series.key(series.getName()));
            stmt.setString(2, series.getName());
            stmt.setString(3, series.getLatestReleased());
            stmt.setString(4, series.getUpcoming());
            if (series.getCheckedAt() == null) {
                stmt.setNull(5, Types.DATE);
            } else {
                stmt.setDate(5, Date.valueOf(series.getCheckedAt()));
            }
            stmt.setString(6, series.getNotes());
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) series.setUpdatedAt(rs.getTimestamp(1).toInstant());
            }
            return series;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to save series", e);
        }
    }

    @Override
    public boolean delete(String name) {
        if (name == null) return false;
        String sql = "DELETE FROM series WHERE name_key = ?";
        try (
            Connection conn = dataSource.getConnection();
            PreparedStatement stmt = conn.prepareStatement(sql)
        ) {
            stmt.setString(1, Series.key(name));
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to delete series", e);
        }
    }

    private Series mapRow(ResultSet rs) throws SQLException {
        Series s = new Series(rs.getString("name"));
        s.setLatestReleased(rs.getString("latest_released"));
        s.setUpcoming(rs.getString("upcoming"));
        s.setNotes(rs.getString("notes"));
        Date checked = rs.getDate("checked_at");
        s.setCheckedAt(checked == null ? null : checked.toLocalDate());
        Timestamp updated = rs.getTimestamp("updated_at");
        s.setUpdatedAt(updated == null ? null : updated.toInstant());
        return s;
    }
}
