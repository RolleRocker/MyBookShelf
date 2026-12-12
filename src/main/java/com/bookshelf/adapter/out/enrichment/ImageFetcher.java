package com.bookshelf.adapter.out.enrichment;

import java.io.IOException;
import java.net.URI;

/** One HTTP GET for an image, without following redirects. A seam for testing redirect handling. */
interface ImageFetcher {

    ImageResponse get(URI uri) throws IOException, InterruptedException;

    /** @param location the Location header, or null */
    record ImageResponse(int status, String location, String contentType, byte[] body) {}
}
