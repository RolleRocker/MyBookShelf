package com.bookshelf.domain.service;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.SeriesNotFoundException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.model.SeriesBook;
import com.bookshelf.domain.model.SeriesBookView;
import com.bookshelf.domain.model.SeriesOverview;
import com.bookshelf.domain.model.SuggestionGroup;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.SeriesBookCoverLoader;
import com.bookshelf.domain.port.out.SeriesBookRepository;

import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Known books per series (out or announced) and the purchase suggestions derived from them. */
public class SeriesBookService {

    public static final int MAX_TITLE_LENGTH = 500;
    public static final int MAX_NOTE_LENGTH = 200;
    public static final int MAX_URL_LENGTH = 2048;
    private static final double SAME_NUMBER = 0.001;

    private final BookRepository books;
    private final SeriesBookRepository repo;
    private final SeriesService series;
    private final SeriesBookCoverLoader covers;
    private final Clock clock;

    public SeriesBookService(BookRepository books, SeriesBookRepository repo, SeriesService series,
                             SeriesBookCoverLoader covers, Clock clock) {
        this.books = books;
        this.repo = repo;
        this.series = series;
        this.covers = covers;
        this.clock = clock;
    }

    // ---- suggestions ----

    public List<SuggestionGroup> suggestions(String status, String seriesFilter) {
        if (status != null && !status.equals("out") && !status.equals("upcoming")) {
            throw new IllegalArgumentException("status must be out or upcoming");
        }
        String filterKey = seriesFilter == null || seriesFilter.isBlank() ? null : Series.key(seriesFilter);
        List<Book> all = books.findAll();
        Map<String, List<Book>> library = libraryByKey(all);
        Map<String, SeriesOverview> overviews = series.overviewsByKey(all);
        Map<String, List<SeriesBook>> known = new LinkedHashMap<>();
        for (SeriesBook b : repo.findAll()) known.computeIfAbsent(b.seriesKey(), k -> new ArrayList<>()).add(b);

        List<SuggestionGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<SeriesBook>> e : known.entrySet()) {
            List<Book> owned = library.get(e.getKey());
            if (owned == null || (filterKey != null && !filterKey.equals(e.getKey()))) continue;
            List<SeriesBookView> views = new ArrayList<>();
            for (SeriesBook b : e.getValue().stream().sorted(Comparator.comparingDouble(SeriesBook::getNumber)).toList()) {
                if (isOwned(owned, b.getNumber())) continue;
                SeriesBookView v = view(b, false);
                if (status != null && v.upcoming != status.equals("upcoming")) continue;
                views.add(v);
            }
            if (views.isEmpty()) continue;
            SuggestionGroup g = new SuggestionGroup();
            Optional<SeriesOverview> overview = Optional.ofNullable(overviews.get(e.getKey()));
            g.series = overview.map(o -> o.name).orElse(owned.get(0).getSeries().trim());
            g.statusText = overview.map(o -> o.statusText).orElse("");
            g.author = commonAuthor(owned);
            g.lastPurchasedAt = owned.stream().map(Book::getPurchasedAt).filter(java.util.Objects::nonNull)
                    .max(Comparator.naturalOrder()).orElse(null);
            g.coverBookId = coverBook(owned);
            g.books = views;
            g.upcomingCount = (int) views.stream().filter(v -> v.upcoming).count();
            g.outCount = views.size() - g.upcomingCount;
            groups.add(g);
        }
        groups.sort(Comparator.comparing((SuggestionGroup g) -> g.outCount == 0)
                .thenComparing(g -> g.series.toLowerCase(Locale.ROOT))
                .thenComparing(g -> g.series));
        return groups;
    }

    public List<SeriesBookView> listForSeries(String name) {
        List<Book> all = books.findAll();
        SeriesOverview overview = overviewOf(all, name);
        List<Book> owned = libraryByKey(all).get(Series.key(name));
        return repo.findBySeries(overview.name).stream()
                .sorted(Comparator.comparingDouble(SeriesBook::getNumber))
                .map(b -> view(b, owned != null && isOwned(owned, b.getNumber())))
                .toList();
    }

    // ---- writes ----

    public SeriesBookView upsert(String seriesName, Map<String, Object> fields) {
        List<Book> all = books.findAll();
        SeriesOverview overview = overviewOf(all, seriesName);
        List<Book> ownedBooks = libraryByKey(all).get(Series.key(seriesName));

        // Validate everything before changing anything.
        double number = number(fields.get("number"));
        String title = null, note = null, url = null, coverUrl = null;
        LocalDate date = null;
        if (fields.containsKey("title")) title = text(fields, "title", MAX_TITLE_LENGTH);
        if (fields.containsKey("releaseNote")) note = text(fields, "releaseNote", MAX_NOTE_LENGTH);
        if (fields.containsKey("releaseDate")) date = date(fields.get("releaseDate"));
        if (fields.containsKey("url")) {
            url = text(fields, "url", MAX_URL_LENGTH);
            if (url != null && !url.regionMatches(true, 0, "https://", 0, 8)) {
                throw new BookValidationException("url must start with https://");
            }
        }
        if (fields.containsKey("coverUrl")) {
            coverUrl = text(fields, "coverUrl", MAX_URL_LENGTH);
            if (coverUrl != null && !coverUrl.regionMatches(true, 0, "https://", 0, 8)) {
                throw new BookValidationException("coverUrl must start with https://");
            }
            if (coverUrl != null && covers != null && !covers.accepts(coverUrl)) {
                throw new BookValidationException("coverUrl host is not allowed; use covers.openlibrary.org, "
                        + "books.google.com, archive.org or m.media-amazon.com");
            }
        }

        SeriesBook row = null;
        for (SeriesBook b : repo.findBySeries(overview.name)) {
            if (Math.abs(b.getNumber() - number) < SAME_NUMBER) { row = b; break; }
        }
        if (row == null) {
            row = new SeriesBook();
            row.setSeriesName(overview.name);
            row.setNumber(number);
        }
        String oldCoverUrl = row.getCoverUrl();
        if (fields.containsKey("title")) row.setTitle(title);
        if (fields.containsKey("releaseNote")) row.setReleaseNote(note);
        if (fields.containsKey("releaseDate")) row.setReleaseDate(date);
        if (fields.containsKey("url")) row.setUrl(url);
        boolean coverChanged = fields.containsKey("coverUrl") && !Objects.equals(oldCoverUrl, coverUrl);
        // Same URL sent again while there is still no cover: try the download again.
        boolean retry = fields.containsKey("coverUrl") && !coverChanged && coverUrl != null && !row.isHasCover();
        if (coverChanged) row.setCoverUrl(coverUrl);
        SeriesBook saved = repo.save(row);
        if (coverChanged) repo.saveCover(saved.getId(), null);
        if ((coverChanged || retry) && coverUrl != null && covers != null) {
            covers.loadCoverAsync(saved.getId(), coverUrl);
        }
        return view(repo.findById(saved.getId()).orElse(saved), ownedBooks != null && isOwned(ownedBooks, number));
    }

    public boolean delete(UUID id) {
        return repo.delete(id);
    }

    public boolean deleteByNumber(String seriesName, double number) {
        for (SeriesBook b : repo.findBySeries(seriesName)) {
            if (Math.abs(b.getNumber() - number) < SAME_NUMBER) return repo.delete(b.getId());
        }
        return false;
    }

    public Optional<byte[]> cover(UUID id) {
        return repo.findCover(id);
    }

    // ---- helpers ----

    private SeriesOverview overviewOf(List<Book> all, String name) {
        if (name == null || name.isBlank()) throw new SeriesNotFoundException(String.valueOf(name));
        SeriesOverview o = series.overviewsByKey(all).get(Series.key(name));
        if (o == null) throw new SeriesNotFoundException(name);
        return o;
    }

    private static Map<String, List<Book>> libraryByKey(List<Book> all) {
        Map<String, List<Book>> groups = new LinkedHashMap<>();
        for (Book b : all) {
            if (b.getSeries() == null || b.getSeries().isBlank()) continue;
            groups.computeIfAbsent(Series.key(b.getSeries()), k -> new ArrayList<>()).add(b);
        }
        return groups;
    }

    private static boolean isOwned(List<Book> owned, double number) {
        for (Book b : owned) {
            if (b.getSeriesNumber() != null && Math.abs(b.getSeriesNumber() - number) < SAME_NUMBER) return true;
        }
        return false;
    }

    private SeriesBookView view(SeriesBook b, boolean owned) {
        SeriesBookView v = new SeriesBookView();
        v.id = b.getId();
        v.series = b.getSeriesName();
        v.number = b.getNumber();
        v.title = b.getTitle();
        v.releaseDate = b.getReleaseDate() == null ? null : b.getReleaseDate().toString();
        v.releaseNote = b.getReleaseNote();
        v.url = b.getUrl();
        v.coverUrl = b.getCoverUrl();
        v.hasCover = b.isHasCover();
        v.upcoming = b.getReleaseDate() != null
                ? b.getReleaseDate().isAfter(LocalDate.now(clock))
                : b.getReleaseNote() != null && !b.getReleaseNote().isBlank();
        v.owned = owned;
        return v;
    }

    /** Most common author among the user's books; on a tie the first one seen. */
    private static String commonAuthor(List<Book> owned) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Book b : owned) {
            if (b.getAuthor() != null && !b.getAuthor().isBlank()) counts.merge(b.getAuthor().trim(), 1, Integer::sum);
        }
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() > bestCount) { best = e.getKey(); bestCount = e.getValue(); }
        }
        return best;
    }

    /** Relies on findAll loading cover data (coverData is transient and set by the repositories). */
    private static UUID coverBook(List<Book> owned) {
        return owned.stream()
                .filter(b -> b.getSeriesNumber() != null && b.getCoverData() != null && b.getCoverData().length > 0)
                .max(Comparator.comparingDouble(Book::getSeriesNumber))
                .map(Book::getId).orElse(null);
    }

    // ---- input ----

    private static double number(Object v) {
        if (v instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isNaN(d) && !Double.isInfinite(d) && d >= 0 && d <= 9999
                    && Math.abs(d * 100 - Math.rint(d * 100)) < 1e-6) {
                return d;
            }
        }
        throw new BookValidationException("number must be a number between 0 and 9999");
    }

    private static String text(Map<String, Object> fields, String key, int max) {
        Object v = fields.get(key);
        if (v == null) return null;
        if (!(v instanceof String s)) throw new BookValidationException(key + " must be a string");
        String t = s.trim();
        if (t.length() > max) throw new BookValidationException(key + " must be at most " + max + " characters");
        return t.isEmpty() ? null : t;
    }

    private static LocalDate date(Object v) {
        if (v == null) return null;
        try {
            if (v instanceof String s) return s.isBlank() ? null : LocalDate.parse(s.trim());
        } catch (DateTimeParseException ignored) {
            // falls through to the error below
        }
        throw new BookValidationException("releaseDate must be a date (YYYY-MM-DD)");
    }
}
