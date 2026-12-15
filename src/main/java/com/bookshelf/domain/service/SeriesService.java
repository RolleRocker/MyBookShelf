package com.bookshelf.domain.service;

import com.bookshelf.domain.exception.BookValidationException;
import com.bookshelf.domain.exception.SeriesNotFoundException;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.model.Series;
import com.bookshelf.domain.model.SeriesOverview;
import com.bookshelf.domain.model.SeriesOverview.BookRef;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.SeriesBookRepository;
import com.bookshelf.domain.port.out.SeriesRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

public class SeriesService {

    public static final int MAX_NAME_LENGTH = 200;
    public static final int MAX_RELEASE_LENGTH = 500;
    public static final int MAX_NOTES_LENGTH = 2000;

    private final BookRepository books;
    private final SeriesRepository series;
    private final SeriesBookRepository seriesBooks;

    public SeriesService(BookRepository books, SeriesRepository series) {
        this(books, series, null);
    }

    public SeriesService(BookRepository books, SeriesRepository series, SeriesBookRepository seriesBooks) {
        this.seriesBooks = seriesBooks;
        this.books = books;
        this.series = series;
    }

    public List<SeriesOverview> overview(boolean activeOnly) {
        return overviewsByKey(books.findAll()).values().stream()
                .filter(o -> !activeOnly || o.active)
                .sorted(Comparator.comparing((SeriesOverview o) -> o.name.toLowerCase(java.util.Locale.ROOT))
                        .thenComparing(o -> o.name))
                .toList();
    }

    /** Overviews for already loaded books, keyed by {@link Series#key}: lets callers avoid reloading the library. */
    public Map<String, SeriesOverview> overviewsByKey(List<Book> allBooks) {
        Map<String, Series> stored = storedByKey();
        Map<String, SeriesOverview> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<Book>> e : groupBooks(allBooks).entrySet()) {
            out.put(e.getKey(), build(e.getValue(), stored.get(e.getKey())));
        }
        return out;
    }

    public Optional<SeriesOverview> find(String name) {
        if (name == null || name.isBlank()) return Optional.empty();
        List<Book> group = groupBooks().get(Series.key(name));
        if (group == null) return Optional.empty();
        return Optional.of(build(group, series.findByName(name).orElse(null)));
    }

    public SeriesOverview update(String name, Map<String, Object> fields) {
        if (name == null || name.isBlank()) throw new SeriesNotFoundException(String.valueOf(name));
        String oldKey = Series.key(name);
        List<Book> group = groupBooks().get(oldKey);
        if (group == null) throw new SeriesNotFoundException(name);

        // Validate everything before changing anything.
        if (fields.containsKey("latestReleased")) text(fields, "latestReleased", MAX_RELEASE_LENGTH);
        if (fields.containsKey("upcoming")) text(fields, "upcoming", MAX_RELEASE_LENGTH);
        if (fields.containsKey("notes")) text(fields, "notes", MAX_NOTES_LENGTH);
        if (fields.containsKey("checkedAt")) date(fields);
        String newName = null;
        if (fields.containsKey("name")) {
            String raw = text(fields, "name", MAX_NAME_LENGTH);
            if (raw == null) throw new BookValidationException("name must not be blank");
            newName = raw;
        }

        Series row = series.findByName(name).orElse(null);
        String finalName = group.get(0).getSeries();
        boolean ontoStoredTarget = false;
        if (newName != null) {
            finalName = newName;
            String newKey = Series.key(newName);
            renameBooks(group, newName);
            if (seriesBooks != null) seriesBooks.renameSeries(name, newName);
            if (!newKey.equals(oldKey)) {
                Series target = series.findByName(newName).orElse(null);
                ontoStoredTarget = target != null;
                if (row != null) {
                    series.delete(name);
                    row = merge(target, row);
                } else {
                    row = target;
                }
            }
            if (row != null) row.setName(newName);
        } else {
            finalName = displayName(group);
        }

        boolean storedFieldGiven = fields.keySet().stream().anyMatch(
                k -> k.equals("latestReleased") || k.equals("upcoming") || k.equals("notes") || k.equals("checkedAt"));
        if (row == null && storedFieldGiven) row = new Series(finalName);
        if (row != null) {
            // Renaming onto an existing series: the target's own values win, the request only fills gaps.
            boolean gapsOnly = ontoStoredTarget;
            if (fields.containsKey("latestReleased") && (!gapsOnly || row.getLatestReleased() == null))
                row.setLatestReleased(text(fields, "latestReleased", MAX_RELEASE_LENGTH));
            if (fields.containsKey("upcoming") && (!gapsOnly || row.getUpcoming() == null))
                row.setUpcoming(text(fields, "upcoming", MAX_RELEASE_LENGTH));
            if (fields.containsKey("notes") && (!gapsOnly || row.getNotes() == null))
                row.setNotes(text(fields, "notes", MAX_NOTES_LENGTH));
            if (fields.containsKey("checkedAt") && (!gapsOnly || row.getCheckedAt() == null))
                row.setCheckedAt(date(fields));
            row.setUpdatedAt(Instant.now());
            series.upsert(row);
        }
        return find(finalName).orElseThrow(() -> new SeriesNotFoundException(name));
    }

    // ---- rename ----

    private void renameBooks(List<Book> group, String newName) {
        Instant now = Instant.now();
        for (Book b : group) {
            // The repositories write the whole object, so changing the one field keeps everything else.
            b.setSeries(newName);
            b.setUpdatedAt(now);
            books.update(b.getId(), b);
        }
    }

    /** The target's non-null fields win; the source only fills what the target lacks. */
    private static Series merge(Series target, Series source) {
        if (target == null) return source;
        if (target.getLatestReleased() == null) target.setLatestReleased(source.getLatestReleased());
        if (target.getUpcoming() == null) target.setUpcoming(source.getUpcoming());
        if (target.getNotes() == null) target.setNotes(source.getNotes());
        if (target.getCheckedAt() == null) target.setCheckedAt(source.getCheckedAt());
        return target;
    }

    // ---- input ----

    /** Trimmed string, blank becomes null. Non-strings and over-long values are rejected. */
    private static String text(Map<String, Object> fields, String key, int max) {
        Object v = fields.get(key);
        if (v == null) return null;
        if (!(v instanceof String s)) throw new BookValidationException(key + " must be a string");
        String t = s.trim();
        if (t.length() > max) throw new BookValidationException(key + " must be at most " + max + " characters");
        return t.isEmpty() ? null : t;
    }

    private static LocalDate date(Map<String, Object> fields) {
        Object v = fields.get("checkedAt");
        if (v == null) return null;
        try {
            if (v instanceof String s) return LocalDate.parse(s.trim());
        } catch (DateTimeParseException ignored) {
            // falls through to the error below
        }
        throw new BookValidationException("checkedAt must be a date (YYYY-MM-DD)");
    }

    // ---- overview ----

    private Map<String, Series> storedByKey() {
        Map<String, Series> map = new LinkedHashMap<>();
        for (Series s : series.findAll()) map.put(Series.key(s.getName()), s);
        return map;
    }

    private Map<String, List<Book>> groupBooks() {
        return groupBooks(books.findAll());
    }

    private static Map<String, List<Book>> groupBooks(List<Book> all) {
        Map<String, List<Book>> groups = new LinkedHashMap<>();
        for (Book b : all) {
            if (b.getSeries() == null || b.getSeries().isBlank()) continue;
            groups.computeIfAbsent(Series.key(b.getSeries()), k -> new ArrayList<>()).add(b);
        }
        return groups;
    }

    /** Most common trimmed spelling; on a tie the first book's. */
    private static String displayName(List<Book> group) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Book b : group) counts.merge(b.getSeries().trim(), 1, Integer::sum);
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() > bestCount) {
                best = e.getKey();
                bestCount = e.getValue();
            }
        }
        return best;
    }

    private static SeriesOverview build(List<Book> group, Series stored) {
        SeriesOverview o = new SeriesOverview();
        o.name = displayName(group);

        Comparator<Book> order = Comparator
                .comparing(Book::getSeriesNumber, Comparator.nullsLast(Comparator.<Double>naturalOrder()))
                .thenComparing(b -> b.getTitle() == null ? "" : b.getTitle().toLowerCase(java.util.Locale.ROOT));
        List<Book> sorted = group.stream().sorted(order).toList();
        o.books = sorted.stream().map(b -> new BookRef(b.getId(), b.getTitle(), b.getSeriesNumber(),
                b.getReadStatus() == null ? null : b.getReadStatus().name(),
                b.getFormat() == null ? null : b.getFormat().name())).toList();

        TreeSet<Double> finished = new TreeSet<>(), reading = new TreeSet<>(),
                notStarted = new TreeSet<>(), dnf = new TreeSet<>(), owned = new TreeSet<>();
        boolean open = false;
        for (Book b : sorted) {
            ReadStatus status = b.getReadStatus();
            if (status == ReadStatus.READING || status == ReadStatus.WANT_TO_READ) open = true;
            Double n = b.getSeriesNumber();
            if (n == null) {
                o.unnumbered++;
                continue;
            }
            owned.add(n);
            if (status == ReadStatus.FINISHED) finished.add(n);
            else if (status == ReadStatus.READING) reading.add(n);
            else if (status == ReadStatus.DNF) dnf.add(n);
            else notStarted.add(n);
        }
        o.finished = new ArrayList<>(finished);
        o.reading = new ArrayList<>(reading);
        o.notStarted = new ArrayList<>(notStarted);
        o.dnf = new ArrayList<>(dnf);

        int maxWhole = 0;
        for (Double n : owned) if (isWhole(n)) maxWhole = Math.max(maxWhole, (int) Math.round(n));
        o.missing = new ArrayList<>();
        for (int i = 1; i <= maxWhole; i++) if (!owned.contains((double) i)) o.missing.add(i);

        o.statusText = statusText(o);
        if (stored != null) {
            o.latestReleased = stored.getLatestReleased();
            o.upcoming = stored.getUpcoming();
            o.notes = stored.getNotes();
            o.checkedAt = stored.getCheckedAt() == null ? null : stored.getCheckedAt().toString();
        }
        o.active = open || !o.missing.isEmpty() || (o.upcoming != null && !o.upcoming.isBlank());
        return o;
    }

    private static String statusText(SeriesOverview o) {
        List<String> parts = new ArrayList<>();
        List<Boolean> single = new ArrayList<>();
        addPart(parts, single, o.finished, "finished");
        addPart(parts, single, o.missing.stream().map(Integer::doubleValue).toList(), "missing");
        addPart(parts, single, o.reading, "reading");
        addPart(parts, single, o.notStarted, "not started");
        addPart(parts, single, o.dnf, "DNF");
        if (!parts.isEmpty()) parts.set(0, (single.get(0) ? "Book " : "Books ") + parts.get(0));
        if (o.unnumbered > 0) parts.add(o.unnumbered + " unnumbered");
        return String.join(" · ", parts);
    }

    private static void addPart(List<String> parts, List<Boolean> single, List<Double> numbers, String label) {
        if (numbers.isEmpty()) return;
        parts.add(ranges(numbers) + " " + label);
        single.add(numbers.size() == 1);
    }

    /** Whole numbers in a run of +1 collapse to "a–b"; fractional numbers stand alone. */
    private static String ranges(List<Double> sorted) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < sorted.size()) {
            double start = sorted.get(i);
            int j = i;
            if (isWhole(start)) {
                while (j + 1 < sorted.size() && isWhole(sorted.get(j + 1))
                        && sorted.get(j + 1) == sorted.get(j) + 1) j++;
            }
            out.add(j > i ? fmt(start) + "–" + fmt(sorted.get(j)) : fmt(start));
            i = j + 1;
        }
        return String.join(", ", out);
    }

    private static boolean isWhole(double n) {
        return n == Math.floor(n);
    }

    private static String fmt(double n) {
        return isWhole(n) ? String.valueOf((long) n) : String.valueOf(n);
    }
}
