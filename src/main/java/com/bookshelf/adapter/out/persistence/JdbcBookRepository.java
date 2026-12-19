package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.port.out.BookRepository;
import com.google.gson.Gson;

import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public class JdbcBookRepository implements BookRepository {

    private final DataSource dataSource;
    private final Gson gson = new Gson(); // subjects column: JSON array of strings

    /**
     * Every column except {@code cover_data}, plus {@code has_cover}. Covers are about 50 KB
     * each, so loading them for every book on every list would move tens of MB per request.
     */
    static final String LIST_COLUMNS = """
            id, title, author, genre, rating, isbn, publisher, publish_date, page_count, subjects,
            read_status, cover_url, reading_progress, review, started_at, finished_at, purchased_at,
            format, series, series_number, created_at, updated_at,
            (cover_data IS NOT NULL AND octet_length(cover_data) > 0) AS has_cover""";

    public JdbcBookRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public List<Book> findAll() {
        String sql = "SELECT " + LIST_COLUMNS + " FROM books ORDER BY created_at ASC";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            List<Book> books = new ArrayList<>();
            while (rs.next()) {
                books.add(BookRowMapper.mapRow(rs));
            }
            return books;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find all books", e);
        }
    }

    @Override
    public List<Book> findByGenre(String genre) {
        String sql = "SELECT " + LIST_COLUMNS + " FROM books WHERE LOWER(genre) = LOWER(?) ORDER BY created_at ASC";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, genre);
            try (ResultSet rs = stmt.executeQuery()) {
                List<Book> books = new ArrayList<>();
                while (rs.next()) {
                    books.add(BookRowMapper.mapRow(rs));
                }
                return books;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find books by genre", e);
        }
    }

    @Override
    public List<Book> findByReadStatus(ReadStatus readStatus) {
        String sql = "SELECT " + LIST_COLUMNS + " FROM books WHERE read_status = ? ORDER BY created_at ASC";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, readStatus.name());
            try (ResultSet rs = stmt.executeQuery()) {
                List<Book> books = new ArrayList<>();
                while (rs.next()) {
                    books.add(BookRowMapper.mapRow(rs));
                }
                return books;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find books by read status", e);
        }
    }

    private String escapeLike(String input) {
        return input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    @Override
    public List<Book> findBySearch(String query) {
        String sql = "SELECT " + LIST_COLUMNS + " FROM books WHERE LOWER(title) LIKE LOWER(?) ESCAPE '\\' OR LOWER(author) LIKE LOWER(?) ESCAPE '\\' ORDER BY created_at ASC";
        String pattern = "%" + escapeLike(query) + "%";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, pattern);
            stmt.setString(2, pattern);
            try (ResultSet rs = stmt.executeQuery()) {
                List<Book> books = new ArrayList<>();
                while (rs.next()) books.add(BookRowMapper.mapRow(rs));
                return books;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to search books", e);
        }
    }

    @Override
    public List<Book> findBySubject(String subject) {
        String sql = "SELECT " + LIST_COLUMNS + " FROM books WHERE LOWER(subjects) LIKE LOWER(?) ESCAPE '\\' ORDER BY created_at ASC";
        String pattern = "%" + escapeLike(subject) + "%";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, pattern);
            try (ResultSet rs = stmt.executeQuery()) {
                List<Book> books = new ArrayList<>();
                while (rs.next()) books.add(BookRowMapper.mapRow(rs));
                return books;
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find books by subject", e);
        }
    }

    @Override
    public Optional<Book> findById(UUID id) {
        String sql = "SELECT * FROM books WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(BookRowMapper.mapRow(rs));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find book by id", e);
        }
    }

    @Override
    public Optional<Book> findByIsbn(String isbn) {
        if (isbn == null) return Optional.empty();
        String sql = "SELECT " + LIST_COLUMNS + " FROM books WHERE isbn = ? ORDER BY created_at ASC LIMIT 1";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, isbn);
            try (ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(BookRowMapper.mapRow(rs));
                }
                return Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to find book by isbn", e);
        }
    }

    @Override
    public Book save(Book book) {
        String sql = """
                INSERT INTO books (id, title, author, genre, rating, isbn, publisher, publish_date,
                    page_count, subjects, read_status, cover_data, cover_url, reading_progress,
                    review, started_at, finished_at, created_at, updated_at,
                    format, series, series_number, purchased_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, book.getId());
            stmt.setString(2, book.getTitle());
            stmt.setString(3, book.getAuthor());
            stmt.setString(4, book.getGenre());
            setNullableInt(stmt, 5, book.getRating());
            stmt.setString(6, book.getIsbn());
            stmt.setString(7, book.getPublisher());
            stmt.setString(8, book.getPublishDate());
            setNullableInt(stmt, 9, book.getPageCount());
            stmt.setString(10, book.getSubjects() != null ? gson.toJson(book.getSubjects()) : null);
            stmt.setString(11, book.getReadStatus().name());
            stmt.setBytes(12, book.getCoverData());
            stmt.setString(13, book.getCoverUrl());
            setNullableInt(stmt, 14, book.getReadingProgress());
            stmt.setString(15, book.getReview());
            setNullableDate(stmt, 16, book.getStartedAt());
            setNullableDate(stmt, 17, book.getFinishedAt());
            stmt.setTimestamp(18, Timestamp.from(book.getCreatedAt()));
            stmt.setTimestamp(19, Timestamp.from(book.getUpdatedAt()));
            setFormatAndSeries(stmt, 20, book);
            setNullableDate(stmt, 23, book.getPurchasedAt());
            stmt.executeUpdate();
            return book;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to save book", e);
        }
    }

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement stmt, int index, Book book) throws SQLException;
    }

    private record Column(String name, Binder binder) {}

    /** Book property name -> column, for {@link #update}. The only source of column names in its SQL. */
    private final Map<String, Column> updatableColumns = Map.ofEntries(
        Map.entry("title", new Column("title", (st, i, b) -> st.setString(i, b.getTitle()))),
        Map.entry("author", new Column("author", (st, i, b) -> st.setString(i, b.getAuthor()))),
        Map.entry("genre", new Column("genre", (st, i, b) -> st.setString(i, b.getGenre()))),
        Map.entry("rating", new Column("rating", (st, i, b) -> setNullableInt(st, i, b.getRating()))),
        Map.entry("isbn", new Column("isbn", (st, i, b) -> st.setString(i, b.getIsbn()))),
        Map.entry("publisher", new Column("publisher", (st, i, b) -> st.setString(i, b.getPublisher()))),
        Map.entry("publishDate", new Column("publish_date", (st, i, b) -> st.setString(i, b.getPublishDate()))),
        Map.entry("pageCount", new Column("page_count", (st, i, b) -> setNullableInt(st, i, b.getPageCount()))),
        Map.entry("subjects", new Column("subjects", (st, i, b) ->
            st.setString(i, b.getSubjects() != null ? gson.toJson(b.getSubjects()) : null))),
        Map.entry("readStatus", new Column("read_status", (st, i, b) -> st.setString(i, b.getReadStatus().name()))),
        Map.entry("coverData", new Column("cover_data", (st, i, b) -> st.setBytes(i, b.getCoverData()))),
        Map.entry("coverUrl", new Column("cover_url", (st, i, b) -> st.setString(i, b.getCoverUrl()))),
        Map.entry("readingProgress", new Column("reading_progress", (st, i, b) -> setNullableInt(st, i, b.getReadingProgress()))),
        Map.entry("review", new Column("review", (st, i, b) -> st.setString(i, b.getReview()))),
        Map.entry("startedAt", new Column("started_at", (st, i, b) -> setNullableDate(st, i, b.getStartedAt()))),
        Map.entry("finishedAt", new Column("finished_at", (st, i, b) -> setNullableDate(st, i, b.getFinishedAt()))),
        Map.entry("purchasedAt", new Column("purchased_at", (st, i, b) -> setNullableDate(st, i, b.getPurchasedAt()))),
        Map.entry("format", new Column("format", (st, i, b) ->
            st.setString(i, b.getFormat() != null ? b.getFormat().name() : null))),
        Map.entry("series", new Column("series", (st, i, b) -> st.setString(i, b.getSeries()))),
        Map.entry("seriesNumber", new Column("series_number", (st, i, b) -> {
            if (b.getSeriesNumber() != null) st.setObject(i, java.math.BigDecimal.valueOf(b.getSeriesNumber()));
            else st.setNull(i, Types.NUMERIC);
        }))
    );

    @Override
    public Optional<Book> update(UUID id, Book book, Set<String> fields) {
        // Sorted for a stable statement text; the names come from updatableColumns, never from input
        List<Column> columns = fields.stream().sorted()
            .map(updatableColumns::get).filter(java.util.Objects::nonNull).toList();
        StringBuilder sql = new StringBuilder("UPDATE books SET ");
        for (Column c : columns) sql.append(c.name()).append(" = ?, ");
        sql.append("updated_at = ? WHERE id = ? RETURNING ").append(LIST_COLUMNS);

        Instant updatedAt = book.getUpdatedAt() != null ? book.getUpdatedAt() : Instant.now();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql.toString())) {
            int index = 1;
            for (Column c : columns) c.binder().bind(stmt, index++, book);
            stmt.setTimestamp(index++, Timestamp.from(updatedAt));
            stmt.setObject(index, id);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(BookRowMapper.mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to update book", e);
        }
    }

    @Override
    public Optional<byte[]> findCover(UUID id) {
        String sql = "SELECT cover_data FROM books WHERE id = ? AND octet_length(cover_data) > 0";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, id);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getBytes(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to load cover", e);
        }
    }

    @Override
    public boolean delete(UUID id) {
        String sql = "DELETE FROM books WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setObject(1, id);
            return stmt.executeUpdate() > 0;
        } catch (SQLException e) {
            throw new RuntimeException("Failed to delete book", e);
        }
    }

    @Override
    public void replaceCover(UUID bookId, byte[] coverData) {
        String sql = "UPDATE books SET cover_data = ?, updated_at = ? WHERE id = ?";
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setBytes(1, coverData);
            stmt.setTimestamp(2, Timestamp.from(Instant.now()));
            stmt.setObject(3, bookId);
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to replace cover", e);
        }
    }

    @Override
    public void applyMetadata(UUID bookId, BookMetadata metadata, byte[] coverData) {
        String sql = """
                UPDATE books SET
                    title = COALESCE(title, ?),
                    author = COALESCE(author, ?),
                    publisher = COALESCE(publisher, ?),
                    publish_date = COALESCE(publish_date, ?),
                    page_count = COALESCE(page_count, ?),
                    subjects = COALESCE(subjects, ?),
                    cover_url = COALESCE(cover_url, ?),
                    genre = COALESCE(genre, ?),
                    cover_data = COALESCE(cover_data, ?),
                    updated_at = ?
                WHERE id = ?
                """;
        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            if (metadata != null) {
                stmt.setString(1, metadata.getTitle());
                stmt.setString(2, metadata.getAuthor());
                stmt.setString(3, metadata.getPublisher());
                stmt.setString(4, metadata.getPublishDate());
                setNullableInt(stmt, 5, metadata.getPageCount());
                stmt.setString(6, metadata.getSubjects() != null ? gson.toJson(metadata.getSubjects()) : null);
                stmt.setString(7, metadata.getCoverUrl());
                stmt.setString(8, metadata.getGenre());
            } else {
                stmt.setString(1, null);
                stmt.setString(2, null);
                stmt.setString(3, null);
                stmt.setString(4, null);
                stmt.setNull(5, Types.INTEGER);
                stmt.setString(6, null);
                stmt.setString(7, null);
                stmt.setString(8, null);
            }
            stmt.setBytes(9, coverData);
            stmt.setTimestamp(10, Timestamp.from(Instant.now()));
            stmt.setObject(11, bookId);
            stmt.executeUpdate();
        } catch (SQLException e) {
            throw new RuntimeException("Failed to update book from Open Library", e);
        }
    }

    /** Binds format, series and series_number at index, index+1, index+2. */
    private void setFormatAndSeries(PreparedStatement stmt, int index, Book book) throws SQLException {
        stmt.setString(index, book.getFormat() != null ? book.getFormat().name() : null);
        stmt.setString(index + 1, book.getSeries());
        if (book.getSeriesNumber() != null) {
            stmt.setObject(index + 2, java.math.BigDecimal.valueOf(book.getSeriesNumber()));
        } else {
            stmt.setNull(index + 2, Types.NUMERIC);
        }
    }

    private void setNullableDate(PreparedStatement stmt, int index, String value) throws SQLException {
        if (value != null) {
            stmt.setDate(index, java.sql.Date.valueOf(value));
        } else {
            stmt.setNull(index, Types.DATE);
        }
    }

    private void setNullableInt(PreparedStatement stmt, int index, Integer value) throws SQLException {
        if (value != null) {
            stmt.setInt(index, value);
        } else {
            stmt.setNull(index, Types.INTEGER);
        }
    }
}
