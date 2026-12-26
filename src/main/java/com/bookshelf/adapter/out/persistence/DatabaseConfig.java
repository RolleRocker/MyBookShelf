package com.bookshelf.adapter.out.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;

public class DatabaseConfig {

    private final HikariDataSource dataSource;

    public DatabaseConfig() {
        this(
            "jdbc:postgresql://" + envOrDefault("DB_HOST", "localhost") + ":"
                + envOrDefault("DB_PORT", "5432") + "/" + envOrDefault("DB_NAME", "bookshelf"),
            envOrDefault("DB_USER", "bookshelf"),
            envOrDefault("DB_PASS", "bookshelf")
        );
    }

    public DatabaseConfig(String jdbcUrl, String user, String password) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(10);

        this.dataSource = new HikariDataSource(config);
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    public void runMigrations() {
        String sql = """
            CREATE TABLE IF NOT EXISTS books (
                id UUID PRIMARY KEY,
                title VARCHAR(255),
                author VARCHAR(255),
                genre VARCHAR(255),
                rating INTEGER DEFAULT 0,
                isbn VARCHAR(13),
                publisher VARCHAR(255),
                publish_date VARCHAR(255),
                page_count INTEGER,
                subjects TEXT,
                read_status VARCHAR(20) NOT NULL,
                cover_url VARCHAR(512),
                created_at TIMESTAMP NOT NULL DEFAULT NOW(),
                updated_at TIMESTAMP NOT NULL DEFAULT NOW()
            );
            CREATE INDEX IF NOT EXISTS idx_books_isbn ON books(isbn);
            CREATE INDEX IF NOT EXISTS idx_books_genre ON books(LOWER(genre));
            CREATE INDEX IF NOT EXISTS idx_books_read_status ON books(read_status);
            ALTER TABLE books ADD COLUMN IF NOT EXISTS cover_data BYTEA;
            """;

        try (
            Connection conn = dataSource.getConnection();
            Statement stmt = conn.createStatement()
        ) {
            stmt.execute(sql);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run migrations", e);
        }

        try (Connection conn = dataSource.getConnection()) {
            conn
                .createStatement()
                .execute(
                    "ALTER TABLE books ADD COLUMN IF NOT EXISTS reading_progress INTEGER DEFAULT NULL"
                );
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run migrations", e);
        }

        try (Connection conn = dataSource.getConnection()) {
            conn
                .createStatement()
                .execute(
                    "ALTER TABLE books ADD COLUMN IF NOT EXISTS review TEXT DEFAULT NULL"
                );
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run migrations", e);
        }

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE books ADD COLUMN IF NOT EXISTS started_at DATE DEFAULT NULL");
            stmt.execute("ALTER TABLE books ADD COLUMN IF NOT EXISTS finished_at DATE DEFAULT NULL");
            stmt.execute("ALTER TABLE books ADD COLUMN IF NOT EXISTS format VARCHAR(20) DEFAULT NULL");
            stmt.execute("ALTER TABLE books ADD COLUMN IF NOT EXISTS series VARCHAR(200) DEFAULT NULL");
            stmt.execute("ALTER TABLE books ADD COLUMN IF NOT EXISTS series_number NUMERIC(6,2) DEFAULT NULL");
            stmt.execute("ALTER TABLE books ADD COLUMN IF NOT EXISTS purchased_at DATE DEFAULT NULL");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_books_series_lower ON books(LOWER(series))");
            // Match the BookService length limits. Re-running is a no-op, and widening a VARCHAR
            // does not rewrite the table.
            stmt.execute("ALTER TABLE books ALTER COLUMN title TYPE VARCHAR(500), "
                + "ALTER COLUMN author TYPE VARCHAR(500), "
                + "ALTER COLUMN publisher TYPE VARCHAR(500), "
                + "ALTER COLUMN cover_url TYPE VARCHAR(2048)");
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run migrations", e);
        }

        // Shelves tables
        try (
            Connection conn = dataSource.getConnection();
            Statement stmt = conn.createStatement()
        ) {
            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS shelves (
                    id UUID PRIMARY KEY,
                    name VARCHAR(100) NOT NULL,
                    description TEXT,
                    notes TEXT,
                    color VARCHAR(7) NOT NULL DEFAULT '#C4975A',
                    sort_field VARCHAR(20) NOT NULL DEFAULT 'custom',
                    sort_direction VARCHAR(4) NOT NULL DEFAULT 'asc',
                    position INTEGER NOT NULL DEFAULT 0,
                    created_at TIMESTAMP NOT NULL DEFAULT NOW(),
                    updated_at TIMESTAMP NOT NULL DEFAULT NOW()
                );
                CREATE UNIQUE INDEX IF NOT EXISTS idx_shelves_name_lower ON shelves(LOWER(name));
                CREATE TABLE IF NOT EXISTS shelf_books (
                    shelf_id UUID NOT NULL REFERENCES shelves(id) ON DELETE CASCADE,
                    book_id UUID NOT NULL REFERENCES books(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL DEFAULT 0,
                    added_at TIMESTAMP NOT NULL DEFAULT NOW(),
                    PRIMARY KEY (shelf_id, book_id)
                );
                """
            );
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run shelves migration", e);
        }

        // Series: user-maintained facts about a series (membership is derived from books.series)
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS series (
                    name_key      VARCHAR(200) PRIMARY KEY,
                    name          VARCHAR(200) NOT NULL,
                    latest_released VARCHAR(500),
                    upcoming        VARCHAR(500),
                    checked_at      DATE,
                    notes           TEXT,
                    updated_at      TIMESTAMP NOT NULL DEFAULT NOW()
                );
                """
            );
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run series migration", e);
        }

        // Known books per series (out or announced), for purchase suggestions
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(
                """
                CREATE TABLE IF NOT EXISTS series_book (
                    id           UUID PRIMARY KEY,
                    series_key   VARCHAR(200) NOT NULL,
                    series_name  VARCHAR(200) NOT NULL,
                    number       NUMERIC(6,2) NOT NULL,
                    title        VARCHAR(500),
                    release_date DATE,
                    release_note VARCHAR(200),
                    url          VARCHAR(2048),
                    cover_url    VARCHAR(2048),
                    cover_data   BYTEA,
                    created_at   TIMESTAMP NOT NULL DEFAULT NOW(),
                    updated_at   TIMESTAMP NOT NULL DEFAULT NOW()
                );
                """
            );
            stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_series_book_key_number ON series_book(series_key, number)");
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run series_book migration", e);
        }

        // Half-star ratings migration: double existing ratings from 1-5 to 2-10 scale
        // Guarded by column type check so it's idempotent (only runs once)
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT data_type FROM information_schema.columns " +
                    "WHERE table_name = 'books' AND column_name = 'rating'")) {
                if (rs.next() && "smallint".equals(rs.getString("data_type"))) {
                    stmt.executeUpdate("ALTER TABLE books ALTER COLUMN rating TYPE INTEGER");
                    stmt.executeUpdate("UPDATE books SET rating = rating * 2 WHERE rating BETWEEN 1 AND 5");
                }
            }
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run half-star rating migration", e);
        }

        // Reading goals table
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS reading_goals (
                    id UUID PRIMARY KEY,
                    year INTEGER NOT NULL UNIQUE CHECK (year BETWEEN 2000 AND 2100),
                    target INTEGER NOT NULL CHECK (target >= 1),
                    created_at TIMESTAMP NOT NULL DEFAULT NOW(),
                    updated_at TIMESTAMP NOT NULL DEFAULT NOW()
                )
                """);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run reading goals migration", e);
        }

        // Users table
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS users (
                    id UUID PRIMARY KEY,
                    username VARCHAR(50) UNIQUE NOT NULL,
                    password_hash VARCHAR(255) NOT NULL,
                    salt VARCHAR(255) NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run users migration", e);
        }

        // Google OAuth columns on users table
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS google_id VARCHAR(255)");
            stmt.execute("ALTER TABLE users ADD COLUMN IF NOT EXISTS email VARCHAR(255)");
            stmt.execute("ALTER TABLE users ALTER COLUMN password_hash DROP NOT NULL");
            stmt.execute("ALTER TABLE users ALTER COLUMN salt DROP NOT NULL");
            stmt.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_users_google_id ON users(google_id) WHERE google_id IS NOT NULL");
        } catch (SQLException e) {
            throw new RuntimeException("Failed to run Google OAuth migration", e);
        }
    }

    public void close() {
        dataSource.close();
    }

    private static String envOrDefault(String key, String defaultValue) {
        String value = System.getenv(key);
        return value != null ? value : defaultValue;
    }
}
