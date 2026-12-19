package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.BookFormat;
import com.bookshelf.domain.model.ReadStatus;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

final class BookRowMapper {

    private static final Gson gson = new Gson(); // subjects column: JSON array of strings

    private BookRowMapper() {}

    static Book mapRow(ResultSet rs) throws SQLException {
        Book book = new Book();
        book.setId(rs.getObject("id", UUID.class));
        book.setTitle(rs.getString("title"));
        book.setAuthor(rs.getString("author"));
        book.setGenre(rs.getString("genre"));
        int rating = rs.getInt("rating");
        book.setRating(rs.wasNull() ? null : rating);
        book.setIsbn(rs.getString("isbn"));
        book.setPublisher(rs.getString("publisher"));
        book.setPublishDate(rs.getString("publish_date"));
        int pageCount = rs.getInt("page_count");
        book.setPageCount(rs.wasNull() ? null : pageCount);
        String subjectsJson = rs.getString("subjects");
        if (subjectsJson != null) {
            book.setSubjects(gson.fromJson(subjectsJson, new TypeToken<List<String>>(){}.getType()));
        }
        book.setReadStatus(ReadStatus.valueOf(rs.getString("read_status")));
        // List queries select has_cover instead of the cover bytes (JdbcBookRepository.LIST_COLUMNS)
        if (hasColumn(rs, "cover_data")) {
            book.setCoverData(rs.getBytes("cover_data"));
        } else {
            book.setHasCover(rs.getBoolean("has_cover"));
        }
        book.setCoverUrl(rs.getString("cover_url"));
        int readingProgress = rs.getInt("reading_progress");
        book.setReadingProgress(rs.wasNull() ? null : readingProgress);
        book.setReview(rs.getString("review"));
        java.sql.Date startedAt = rs.getDate("started_at");
        book.setStartedAt(startedAt != null ? startedAt.toString() : null);
        java.sql.Date finishedAt = rs.getDate("finished_at");
        book.setFinishedAt(finishedAt != null ? finishedAt.toString() : null);
        java.sql.Date purchasedAt = rs.getDate("purchased_at");
        book.setPurchasedAt(purchasedAt != null ? purchasedAt.toString() : null);
        String format = rs.getString("format");
        book.setFormat(format != null ? BookFormat.valueOf(format) : null);
        book.setSeries(rs.getString("series"));
        java.math.BigDecimal seriesNumber = rs.getBigDecimal("series_number");
        book.setSeriesNumber(seriesNumber != null ? seriesNumber.doubleValue() : null);
        Timestamp createdAt = rs.getTimestamp("created_at");
        if (createdAt != null) book.setCreatedAt(createdAt.toInstant());
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        if (updatedAt != null) book.setUpdatedAt(updatedAt.toInstant());
        return book;
    }

    private static boolean hasColumn(ResultSet rs, String name) throws SQLException {
        var meta = rs.getMetaData();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            if (name.equalsIgnoreCase(meta.getColumnLabel(i))) return true;
        }
        return false;
    }
}
