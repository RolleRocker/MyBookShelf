package com.bookshelf.adapter.out.enrichment;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.enrichment.ImageFetcher.ImageResponse;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Cover downloads follow redirects only through the SSRF allowlist. Uses scripted responses,
 * no network: the chain below is what Open Library serves (checked 2026-12-13).
 */
class CoverDownloadTest {

    private static final String ISBN = "9780441013593";
    private static final String COVER = "https://covers.openlibrary.org/b/isbn/" + ISBN + "-L.jpg";
    private static final String ARCHIVE = "https://archive.org/download/l_covers_0014/l_covers_0014_85.zip/0014856017-L.jpg";
    private static final String MIRROR = "https://ia800505.us.archive.org/view_archive.php?archive=/35/items/l_covers_0014/l_covers_0014_85.zip&file=0014856017-L.jpg";
    private static final byte[] JPEG = new byte[27_820];

    /** Serves scripted responses and records every URL requested. */
    private static class ScriptedFetcher implements ImageFetcher {
        final Map<String, ImageResponse> responses = new HashMap<>();
        final List<String> requested = new ArrayList<>();

        ScriptedFetcher redirect(String from, String to) {
            responses.put(from, new ImageResponse(302, to, null, new byte[0]));
            return this;
        }

        ScriptedFetcher image(String url) {
            responses.put(url, new ImageResponse(200, null, "image/jpeg", JPEG));
            return this;
        }

        @Override
        public ImageResponse get(URI uri) {
            requested.add(uri.toString());
            ImageResponse r = responses.get(uri.toString());
            if (r == null) fail("unexpected request to " + uri);
            return r;
        }
    }

    @Test
    void followsOpenLibraryRedirectChainThroughArchiveOrg() {
        ScriptedFetcher fetcher = new ScriptedFetcher()
            .redirect(COVER, ARCHIVE)
            .redirect(ARCHIVE, MIRROR)
            .image(MIRROR);

        byte[] cover = new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN);

        assertArrayEquals(JPEG, cover);
        assertEquals(List.of(COVER, ARCHIVE, MIRROR), fetcher.requested);
    }

    @Test
    void resolvesRelativeRedirects() {
        String relative = "/b/id/15265842-L.jpg";
        ScriptedFetcher fetcher = new ScriptedFetcher()
            .redirect(COVER, relative)
            .image("https://covers.openlibrary.org" + relative);

        assertArrayEquals(JPEG, new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN));
    }

    @Test
    void blocksRedirectToHostOutsideAllowlist() {
        ScriptedFetcher fetcher = new ScriptedFetcher().redirect(COVER, "https://evil.example/x.jpg");

        assertNull(new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN));
        assertEquals(List.of(COVER), fetcher.requested, "the blocked host must never be requested");
    }

    @Test
    void blocksRedirectToInternalAddress() {
        ScriptedFetcher fetcher = new ScriptedFetcher().redirect(COVER, "https://169.254.169.254/latest/meta-data");

        assertNull(new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN));
        assertEquals(List.of(COVER), fetcher.requested);
    }

    @Test
    void blocksLookalikeArchiveHosts() {
        for (String host : List.of("archive.org.evil.example", "evilarchive.org", "us.archive.org.evil.example")) {
            ScriptedFetcher fetcher = new ScriptedFetcher().redirect(COVER, "https://" + host + "/x.jpg");
            assertNull(new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN), host);
            assertEquals(List.of(COVER), fetcher.requested, host);
        }
    }

    @Test
    void blocksRedirectDowngradeToHttp() {
        ScriptedFetcher fetcher = new ScriptedFetcher().redirect(COVER, "http://archive.org/x.jpg");

        assertNull(new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN));
        assertEquals(List.of(COVER), fetcher.requested);
    }

    @Test
    void givesUpOnRedirectLoops() {
        ScriptedFetcher fetcher = new ScriptedFetcher()
            .redirect(COVER, ARCHIVE)
            .redirect(ARCHIVE, COVER);

        assertNull(new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN));
        assertTrue(fetcher.requested.size() <= 4, "requests: " + fetcher.requested);
    }

    @Test
    void redirectWithoutLocationFails() {
        ScriptedFetcher fetcher = new ScriptedFetcher().redirect(COVER, null);

        assertNull(new OpenLibraryClient(fetcher).fetchCoverByIsbn(ISBN));
    }

    @Test
    void rejectsPlaceholderAndNonImageResponses() {
        ScriptedFetcher tiny = new ScriptedFetcher();
        tiny.responses.put(COVER, new ImageResponse(200, null, "image/jpeg", new byte[43]));
        assertNull(new OpenLibraryClient(tiny).fetchCoverByIsbn(ISBN), "1x1 placeholder");

        ScriptedFetcher html = new ScriptedFetcher();
        html.responses.put(COVER, new ImageResponse(200, null, "text/html", JPEG));
        assertNull(new OpenLibraryClient(html).fetchCoverByIsbn(ISBN), "not an image");
    }

    @Test
    void allowsAudibleCoverHost() {
        String audible = "https://m.media-amazon.com/images/I/51xXkcoDpzL._SL500_.jpg";
        ScriptedFetcher fetcher = new ScriptedFetcher().image(audible);

        assertArrayEquals(JPEG, new OpenLibraryClient(fetcher).fetchCoverByUrl(audible));
    }

    @Test
    void blocksUntrustedStartingUrl() {
        ScriptedFetcher fetcher = new ScriptedFetcher();

        assertNull(new OpenLibraryClient(fetcher).fetchCoverByUrl("https://evil.example/cover.jpg"));
        assertTrue(fetcher.requested.isEmpty());
    }
}
