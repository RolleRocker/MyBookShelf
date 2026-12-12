package com.bookshelf.framework.http;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

/** What RequestLogger actually hands to logback, captured with a ListAppender. */
class RequestLoggerTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger(RequestLogger.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private Level originalLevel;

    @BeforeEach
    void attach() {
        originalLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG); // capture DEBUG too, so a demoted line is still checked
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
        logger.setLevel(originalLevel);
    }

    private static HttpRequest request(String method, String path) {
        return new HttpRequest(method, path, Map.of(), Map.of(), null);
    }

    private Level loggedLevel(HttpRequest request, HttpResponse response) {
        RequestLogger.log(request, response, 1, "127.0.0.1");
        assertEquals(1, appender.list.size(), "one line per request");
        return appender.list.get(0).getLevel();
    }

    @Test
    void successfulHealthCheckIsDebugSoItStaysOutOfTheDefaultLog() {
        assertEquals(Level.DEBUG, loggedLevel(request("GET", "/health"), HttpResponse.ok("{}")));
    }

    @Test
    void failingHealthCheckIsStillAnError() {
        assertEquals(Level.ERROR,
            loggedLevel(request("GET", "/health"), HttpResponse.internalServerError("down")));
    }

    @Test
    void rejectedHealthCheckIsStillAWarning() {
        assertEquals(Level.WARN,
            loggedLevel(request("GET", "/health"), HttpResponse.badRequest("bad")));
    }

    @Test
    void otherSuccessfulRequestsStayInfo() {
        assertEquals(Level.INFO, loggedLevel(request("GET", "/books"), HttpResponse.ok("[]")));
    }

    @Test
    void onlyTheExactHealthPathIsDemoted() {
        assertEquals(Level.INFO, loggedLevel(request("GET", "/health/extra"), HttpResponse.ok("{}")));
    }

    @Test
    void nonGetHealthRequestStaysInfo() {
        assertEquals(Level.INFO, loggedLevel(request("POST", "/health"), HttpResponse.ok("{}")));
    }

    @Test
    void malformedRequestWithoutParsedRequestIsAWarning() {
        assertEquals(Level.WARN, loggedLevel(null, HttpResponse.badRequest("bad")));
    }
}
