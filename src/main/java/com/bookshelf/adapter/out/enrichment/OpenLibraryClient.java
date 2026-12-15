package com.bookshelf.adapter.out.enrichment;

import com.bookshelf.domain.model.BookMetadata;
import com.bookshelf.domain.port.out.BookMetadataFetcher;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class OpenLibraryClient implements BookMetadataFetcher {

    private static final Logger logger = LoggerFactory.getLogger(OpenLibraryClient.class);
    private static final int MAX_IMAGE_SIZE = 5 * 1024 * 1024; // 5 MB
    private static final int MAX_JSON_SIZE = 1 * 1024 * 1024;  // 1 MB
    /** Exact hosts images may come from, plus any {@code *.us.archive.org} mirror. */
    private static final Set<String> ALLOWED_IMAGE_HOSTS = Set.of(
        "covers.openlibrary.org", "books.google.com", "archive.org",
        "m.media-amazon.com" // Audible covers, from imported audiobooks
    );
    /** Open Library covers redirect twice: covers.openlibrary.org -> archive.org -> mirror. */
    private static final int MAX_IMAGE_REDIRECTS = 3;

    private final HttpClient httpClient;
    private final String userAgent;
    private final String googleBooksApiKey;
    private final ImageFetcher imageFetcher;

    public OpenLibraryClient() {
        this(null);
    }

    /** @param imageFetcher replaces the HTTP image download (tests); null = real HTTP */
    OpenLibraryClient(ImageFetcher imageFetcher) {
        this.httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        this.userAgent = "MyBookShelf/1.0 (personal project)";
        String key = System.getenv("GOOGLE_BOOKS_API_KEY");
        this.googleBooksApiKey = (key != null && !key.isEmpty()) ? key : null;
        this.imageFetcher = imageFetcher != null ? imageFetcher : this::httpGetImage;
    }

    @Override
    public BookMetadata fetchByIsbn(String isbn) {
        try {
            BookMetadata metadata = fetchMetadata(isbn);
            if (metadata == null || metadata.getTitle() == null) {
                logger.info("Falling back to Google Books for ISBN {}", isbn);
                BookMetadata googleMetadata = fetchGoogleBooksMetadata(isbn);
                if (googleMetadata != null) {
                    metadata = mergeMetadata(metadata, googleMetadata);
                }
            }
            return metadata;
        } catch (Exception e) {
            logger.warn("Metadata fetch failed for ISBN {}: {}", isbn, e.getMessage());
            return null;
        }
    }

    @Override
    public byte[] fetchCoverByIsbn(String isbn) {
        try {
            return downloadCover(isbn);
        } catch (Exception e) {
            logger.warn("Cover fetch failed for ISBN {}: {}", isbn, e.getMessage());
            return null;
        }
    }

    @Override
    public byte[] fetchCoverByUrl(String url) {
        try {
            return downloadImageBytes(url);
        } catch (Exception e) {
            logger.warn("Cover download failed from URL: {}", e.getMessage());
            return null;
        }
    }

    private BookMetadata fetchMetadata(String isbn)
        throws IOException, InterruptedException {
        String url =
            "https://openlibrary.org/api/books?bibkeys=ISBN:" +
            isbn +
            "&jscmd=data&format=json";
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("User-Agent", userAgent)
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();

        HttpResponse<String> response = httpClient.send(
            request,
            HttpResponse.BodyHandlers.ofString()
        );
        if (response.statusCode() != 200) {
            return null;
        }
        if (response.body().length() > MAX_JSON_SIZE) {
            logger.warn("Open Library response too large ({} chars) for ISBN {}", response.body().length(), isbn);
            return null;
        }

        JsonObject root = JsonParser.parseString(
            response.body()
        ).getAsJsonObject();
        String key = "ISBN:" + isbn;
        if (!root.has(key)) {
            return null;
        }

        JsonObject bookData = root.getAsJsonObject(key);
        BookMetadata metadata = new BookMetadata();

        // Title
        if (bookData.has("title") && !bookData.get("title").isJsonNull()) {
            metadata.setTitle(bookData.get("title").getAsString());
        }

        // Authors — first entry in authors array
        if (bookData.has("authors") && bookData.get("authors").isJsonArray()) {
            JsonArray authors = bookData.getAsJsonArray("authors");
            if (!authors.isEmpty()) {
                JsonElement first = authors.get(0);
                if (
                    first.isJsonObject() && first.getAsJsonObject().has("name")
                ) {
                    metadata.setAuthor(
                        first.getAsJsonObject().get("name").getAsString()
                    );
                }
            }
        }

        // Publisher — first entry in publishers array
        if (
            bookData.has("publishers") &&
            bookData.get("publishers").isJsonArray()
        ) {
            JsonArray publishers = bookData.getAsJsonArray("publishers");
            if (!publishers.isEmpty()) {
                JsonElement first = publishers.get(0);
                if (
                    first.isJsonObject() && first.getAsJsonObject().has("name")
                ) {
                    metadata.setPublisher(
                        first.getAsJsonObject().get("name").getAsString()
                    );
                }
            }
        }

        // Publish date
        if (
            bookData.has("publish_date") &&
            !bookData.get("publish_date").isJsonNull()
        ) {
            metadata.setPublishDate(bookData.get("publish_date").getAsString());
        }

        // Page count
        if (
            bookData.has("number_of_pages") &&
            !bookData.get("number_of_pages").isJsonNull()
        ) {
            metadata.setPageCount(bookData.get("number_of_pages").getAsInt());
        }

        // Subjects — extract name field from each object, limit to 10
        if (
            bookData.has("subjects") && bookData.get("subjects").isJsonArray()
        ) {
            JsonArray subjectsArray = bookData.getAsJsonArray("subjects");
            List<String> subjects = new ArrayList<>();
            int limit = Math.min(subjectsArray.size(), 10);
            for (int i = 0; i < limit; i++) {
                JsonElement elem = subjectsArray.get(i);
                if (elem.isJsonObject() && elem.getAsJsonObject().has("name")) {
                    subjects.add(
                        elem.getAsJsonObject().get("name").getAsString()
                    );
                }
            }
            if (!subjects.isEmpty()) {
                metadata.setSubjects(subjects);
                metadata.setGenre(BookMetadata.deriveGenre(subjects));
            }
        }

        // Cover URL — use large size
        if (bookData.has("cover") && bookData.get("cover").isJsonObject()) {
            JsonObject cover = bookData.getAsJsonObject("cover");
            if (cover.has("large") && !cover.get("large").isJsonNull()) {
                metadata.setCoverUrl(cover.get("large").getAsString());
            }
        }

        return metadata;
    }

    private byte[] downloadCover(String isbn) throws IOException, InterruptedException {
        String url = "https://covers.openlibrary.org/b/isbn/" + isbn + "-L.jpg";
        return downloadImageBytes(url);
    }

    private BookMetadata fetchGoogleBooksMetadata(String isbn)
        throws IOException, InterruptedException {
        String url =
            "https://www.googleapis.com/books/v1/volumes?q=isbn:" +
            isbn +
            (googleBooksApiKey != null ? "&key=" + googleBooksApiKey : "");
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("User-Agent", userAgent)
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();

        HttpResponse<String> response = httpClient.send(
            request,
            HttpResponse.BodyHandlers.ofString()
        );
        if (response.statusCode() != 200) {
            logger.warn("Google Books API returned {} for ISBN {}", response.statusCode(), isbn);
            return null;
        }
        if (response.body().length() > MAX_JSON_SIZE) {
            logger.warn("Google Books response too large ({} chars) for ISBN {}", response.body().length(), isbn);
            return null;
        }
        return parseGoogleBooksResponse(response.body());
    }

    public BookMetadata parseGoogleBooksResponse(String jsonBody) {
        JsonObject root = JsonParser.parseString(jsonBody).getAsJsonObject();
        if (!root.has("items") || !root.get("items").isJsonArray()) {
            return null;
        }
        JsonArray items = root.getAsJsonArray("items");
        if (items.isEmpty()) {
            return null;
        }

        JsonObject volumeInfo = items
            .get(0)
            .getAsJsonObject()
            .getAsJsonObject("volumeInfo");
        if (volumeInfo == null) {
            return null;
        }

        BookMetadata metadata = new BookMetadata();

        if (volumeInfo.has("title") && !volumeInfo.get("title").isJsonNull()) {
            metadata.setTitle(volumeInfo.get("title").getAsString());
        }

        if (
            volumeInfo.has("authors") && volumeInfo.get("authors").isJsonArray()
        ) {
            JsonArray authors = volumeInfo.getAsJsonArray("authors");
            if (!authors.isEmpty()) {
                metadata.setAuthor(authors.get(0).getAsString());
            }
        }

        if (
            volumeInfo.has("publisher") &&
            !volumeInfo.get("publisher").isJsonNull()
        ) {
            metadata.setPublisher(volumeInfo.get("publisher").getAsString());
        }

        if (
            volumeInfo.has("publishedDate") &&
            !volumeInfo.get("publishedDate").isJsonNull()
        ) {
            metadata.setPublishDate(
                volumeInfo.get("publishedDate").getAsString()
            );
        }

        if (
            volumeInfo.has("pageCount") &&
            !volumeInfo.get("pageCount").isJsonNull()
        ) {
            metadata.setPageCount(volumeInfo.get("pageCount").getAsInt());
        }

        if (
            volumeInfo.has("categories") &&
            volumeInfo.get("categories").isJsonArray()
        ) {
            JsonArray categoriesArray = volumeInfo.getAsJsonArray("categories");
            List<String> subjects = new ArrayList<>();
            int limit = Math.min(categoriesArray.size(), 10);
            for (int i = 0; i < limit; i++) {
                JsonElement elem = categoriesArray.get(i);
                if (elem.isJsonPrimitive()) {
                    subjects.add(elem.getAsString());
                }
            }
            if (!subjects.isEmpty()) {
                metadata.setSubjects(subjects);
                metadata.setGenre(BookMetadata.deriveGenre(subjects));
            }
        }

        if (
            volumeInfo.has("imageLinks") &&
            volumeInfo.get("imageLinks").isJsonObject()
        ) {
            JsonObject imageLinks = volumeInfo.getAsJsonObject("imageLinks");
            if (
                imageLinks.has("thumbnail") &&
                !imageLinks.get("thumbnail").isJsonNull()
            ) {
                String coverUrl = imageLinks.get("thumbnail").getAsString();
                // Upgrade to larger image and HTTPS
                coverUrl = coverUrl.replace("zoom=1", "zoom=3");
                coverUrl = coverUrl.replace("http://", "https://");
                metadata.setCoverUrl(coverUrl);
            }
        }

        return metadata;
    }

    /** Shared by the cover download and by SeriesBookCoverService.accepts. */
    static boolean isAllowedImageUrl(String imageUrl) {
        try {
            URI uri = URI.create(imageUrl);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (!"https".equals(scheme) || host == null) return false;
            return ALLOWED_IMAGE_HOSTS.contains(host)
                || host.endsWith(".us.archive.org");
        } catch (Exception e) {
            return false;
        }
    }

    private byte[] downloadImageBytes(String imageUrl)
        throws IOException, InterruptedException {
        if (!isAllowedImageUrl(imageUrl)) {
            logger.warn("Blocked image download from untrusted URL: {}", imageUrl);
            return null;
        }

        // Follow redirects by hand so every hop is checked against the SSRF allowlist
        URI uri = URI.create(imageUrl);
        ImageFetcher.ImageResponse response = imageFetcher.get(uri);
        for (int redirects = 0; response.status() >= 300 && response.status() < 400; redirects++) {
            if (redirects == MAX_IMAGE_REDIRECTS) {
                logger.warn("Too many redirects for image URL: {}", imageUrl);
                return null;
            }
            URI next;
            try {
                next = response.location() == null ? null : uri.resolve(response.location());
            } catch (IllegalArgumentException e) {
                next = null;
            }
            if (next == null || !isAllowedImageUrl(next.toString())) {
                logger.warn("Blocked redirect from image URL to untrusted location: {}", response.location());
                return null;
            }
            uri = next;
            response = imageFetcher.get(uri);
        }

        if (response.status() != 200) {
            return null;
        }

        String contentType = response.contentType() != null ? response.contentType() : "";
        if (!contentType.startsWith("image/")) {
            return null;
        }

        byte[] data = response.body();
        if (data.length < 1024 || data.length > MAX_IMAGE_SIZE) {
            return null;
        }
        return data;
    }

    private ImageFetcher.ImageResponse httpGetImage(URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder()
            .uri(uri)
            .header("User-Agent", userAgent)
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build();
        HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        return new ImageFetcher.ImageResponse(
            response.statusCode(),
            response.headers().firstValue("Location").orElse(null),
            response.headers().firstValue("content-type").orElse(null),
            response.body());
    }

    // Merge two metadata objects. Primary (Open Library) wins; fallback fills gaps.
    public static BookMetadata mergeMetadata(
        BookMetadata primary,
        BookMetadata fallback
    ) {
        if (primary == null) return fallback;
        if (fallback == null) return primary;

        if (primary.getTitle() == null) primary.setTitle(fallback.getTitle());
        if (primary.getAuthor() == null) primary.setAuthor(
            fallback.getAuthor()
        );
        if (primary.getPublisher() == null) primary.setPublisher(
            fallback.getPublisher()
        );
        if (primary.getPublishDate() == null) primary.setPublishDate(
            fallback.getPublishDate()
        );
        if (primary.getPageCount() == null) primary.setPageCount(
            fallback.getPageCount()
        );
        if (primary.getSubjects() == null) primary.setSubjects(
            fallback.getSubjects()
        );
        if (primary.getCoverUrl() == null) primary.setCoverUrl(
            fallback.getCoverUrl()
        );
        if (primary.getGenre() == null) primary.setGenre(fallback.getGenre());

        return primary;
    }
}
