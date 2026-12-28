package com.bookshelf;

import com.bookshelf.adapter.in.http.AuthController;
import com.bookshelf.adapter.in.http.BookController;
import com.bookshelf.adapter.in.http.BookCsvController;
import com.bookshelf.adapter.in.http.BookStatsController;
import com.bookshelf.adapter.in.http.GoalController;
import com.bookshelf.adapter.in.http.SeriesBookController;
import com.bookshelf.adapter.in.http.SeriesController;
import com.bookshelf.adapter.in.http.ShelfController;
import com.bookshelf.adapter.in.mcp.McpController;
import com.bookshelf.adapter.out.auth.GoogleTokenVerifier;
import com.bookshelf.adapter.out.auth.JwtUtil;
import com.bookshelf.adapter.out.auth.Pbkdf2PasswordHasher;
import com.bookshelf.adapter.out.enrichment.BookEnrichmentService;
import com.bookshelf.adapter.out.enrichment.OpenLibraryClient;
import com.bookshelf.adapter.out.enrichment.SeriesBookCoverService;
import com.bookshelf.adapter.out.persistence.DatabaseConfig;
import com.bookshelf.adapter.out.persistence.JdbcBookRepository;
import com.bookshelf.adapter.out.persistence.JdbcGoalRepository;
import com.bookshelf.adapter.out.persistence.JdbcSeriesBookRepository;
import com.bookshelf.adapter.out.persistence.JdbcSeriesRepository;
import com.bookshelf.adapter.out.persistence.JdbcShelfRepository;
import com.bookshelf.domain.service.SeriesBookService;
import com.bookshelf.domain.service.SeriesService;
import com.bookshelf.domain.service.ShelfService;
import com.bookshelf.adapter.out.persistence.JdbcUserRepository;
import com.bookshelf.domain.port.out.BookRepository;
import com.bookshelf.domain.port.out.GoalRepository;
import com.bookshelf.domain.port.out.ShelfRepository;
import com.bookshelf.domain.port.out.TokenService;
import com.bookshelf.domain.port.out.UserRepository;
import com.bookshelf.domain.service.BookService;
import com.bookshelf.domain.service.GoalService;
import com.bookshelf.framework.http.AuthMiddleware;
import com.bookshelf.framework.http.HttpServer;
import com.bookshelf.framework.http.LocalOnlyGuard;
import com.bookshelf.framework.http.RateLimiter;
import com.bookshelf.framework.http.Router;
import com.bookshelf.framework.http.StaticFileHandler;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.nio.file.Files;
import java.util.Map;
import java.util.Set;
import java.nio.file.Path;

public class App {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(App.class);

    public static void main(String[] args) throws Exception {
        Path staticDir = Path.of("static");
        Files.createDirectories(staticDir);

        DatabaseConfig dbConfig = new DatabaseConfig();
        dbConfig.runMigrations();

        BookRepository repository = new JdbcBookRepository(
            dbConfig.getDataSource()
        );
        ShelfRepository shelfRepository = new JdbcShelfRepository(
            dbConfig.getDataSource()
        );
        OpenLibraryClient openLibraryClient = new OpenLibraryClient();
        BookEnrichmentService openLibraryService = new BookEnrichmentService(
            repository,
            openLibraryClient
        );
        BookService bookService = new BookService(repository, openLibraryService);
        BookController controller = new BookController(
            repository,
            bookService,
            shelfRepository
        );
        BookStatsController statsController = new BookStatsController(repository);
        BookCsvController csvController = new BookCsvController(repository, bookService);
        ShelfService shelfService = new ShelfService(shelfRepository);
        ShelfController shelfController = new ShelfController(
            shelfRepository,
            repository,
            shelfService
        );
        GoalRepository goalRepository = new JdbcGoalRepository(
            dbConfig.getDataSource()
        );
        GoalService goalService = new GoalService(goalRepository, repository, Clock.systemDefaultZone());
        GoalController goalController = new GoalController(
            goalRepository,
            goalService
        );
        JdbcSeriesBookRepository seriesBookRepository = new JdbcSeriesBookRepository(dbConfig.getDataSource());
        SeriesService seriesService = new SeriesService(
            repository,
            new JdbcSeriesRepository(dbConfig.getDataSource()),
            seriesBookRepository
        );
        SeriesController seriesController = new SeriesController(seriesService);
        SeriesBookCoverService seriesBookCoverService = new SeriesBookCoverService(seriesBookRepository, openLibraryClient);
        SeriesBookService seriesBookService = new SeriesBookService(
            repository, seriesBookRepository, seriesService, seriesBookCoverService, Clock.systemDefaultZone());
        SeriesBookController seriesBookController = new SeriesBookController(seriesBookService);
        McpController mcpController = new McpController(
            repository,
            shelfRepository,
            seriesService,
            seriesBookService,
            bookService,
            shelfService,
            goalService
        );
        JwtUtil jwtUtil = new JwtUtil();
        UserRepository userRepository = new JdbcUserRepository(dbConfig.getDataSource());
        String googleClientId = System.getenv("GOOGLE_CLIENT_ID");
        GoogleTokenVerifier googleTokenVerifier = null;
        if (googleClientId != null && !googleClientId.isEmpty()) {
            googleTokenVerifier = new GoogleTokenVerifier(googleClientId);
            logger.info("Google OAuth enabled (client ID configured)");
        }
        boolean registrationEnabled = "true".equalsIgnoreCase(System.getenv("REGISTRATION_ENABLED"));
        if (registrationEnabled) {
            logger.warn("REGISTRATION_ENABLED=true - anyone who can reach this server can create an account");
        }
        boolean authDisabled = "true".equalsIgnoreCase(System.getenv("AUTH_DISABLED"));
        AuthController authController = new AuthController(
            userRepository, jwtUtil, new Pbkdf2PasswordHasher(), googleTokenVerifier, googleClientId,
            registrationEnabled, !authDisabled);
        String mcpApiKey = System.getenv("MCP_API_KEY");
        if (mcpApiKey == null || mcpApiKey.isEmpty()) {
            logger.info("MCP_API_KEY not set - /mcp accepts only user JWTs");
        } else if (mcpApiKey.length() < MIN_MCP_API_KEY_LENGTH) {
            logger.warn("MCP_API_KEY is shorter than {} characters - use a long random value", MIN_MCP_API_KEY_LENGTH);
        }
        AuthMiddleware authMiddleware = authDisabled ? null : createAuthMiddleware(jwtUtil, mcpApiKey);
        InetAddress bindAddress = resolveBindAddress(authDisabled, System.getenv("BIND_ADDRESS"));
        if (authDisabled) {
            logger.warn("==========================================================");
            logger.warn(" AUTH_DISABLED=true - DEV MODE: NO LOGIN REQUIRED.");
            logger.warn(" Anyone who can reach {} can read and modify all data.",
                bindAddress == null ? "this server (all interfaces)" : bindAddress.getHostAddress());
            logger.warn(" Never use this setting on a server reachable by others.");
            logger.warn("==========================================================");
        }
        Router router = createRouter(
            controller,
            statsController,
            csvController,
            shelfController,
            mcpController,
            goalController,
            authController
        );
        addSeriesRoutes(router, seriesController);
        addSeriesBookRoutes(router, seriesBookController);

        StaticFileHandler staticHandler = new StaticFileHandler(staticDir);
        router.setFallbackHandler(staticHandler::handle);

        String portEnv = System.getenv("APP_PORT");
        int port = 8080;
        if (portEnv != null) {
            try {
                port = Integer.parseInt(portEnv);
            } catch (NumberFormatException e) {
                logger.warn("Invalid APP_PORT '{}', defaulting to 8080", portEnv);
            }
        }
        HttpServer server = new HttpServer(port, router, authMiddleware, bindAddress,
            authDisabled ? new LocalOnlyGuard() : null)
            .withRateLimiter(createAuthRateLimiter());
        server.start();
        logger.info("Bookshelf server started on port {}", port);

        Runtime.getRuntime().addShutdownHook(
            new Thread(() -> {
                try {
                    openLibraryService.shutdown();
                } catch (Exception e) {
                    logger.error("Shutdown error: {}", e.getMessage());
                }
                try {
                    server.stop();
                } catch (Exception e) {
                    logger.error("Shutdown error: {}", e.getMessage());
                }
                try {
                    seriesBookCoverService.shutdown();
                } catch (Exception e) {
                    logger.error("Shutdown error: {}", e.getMessage());
                }
                try {
                    dbConfig.close();
                } catch (Exception e) {
                    logger.error("Shutdown error: {}", e.getMessage());
                }
            })
        );

        // Block main thread to keep JVM alive (accept thread is daemon)
        Thread.currentThread().join();
    }

    private static final int MIN_MCP_API_KEY_LENGTH = 32;

    /**
     * Interface to listen on. An explicit BIND_ADDRESS always wins. Otherwise, with auth
     * disabled the server listens on loopback only, so dev mode is never exposed to the
     * network by accident; with auth enabled it listens on all interfaces (null).
     *
     * <p>In Docker, set BIND_ADDRESS=0.0.0.0 (the container must accept forwarded traffic)
     * and restrict exposure with the port mapping instead, e.g. {@code 127.0.0.1:8080:8080}.
     */
    public static InetAddress resolveBindAddress(boolean authDisabled, String bindAddressEnv) throws UnknownHostException {
        if (bindAddressEnv != null && !bindAddressEnv.isBlank()) {
            return InetAddress.getByName(bindAddressEnv.trim());
        }
        return authDisabled ? InetAddress.getLoopbackAddress() : null;
    }

    /**
     * Single source of truth for which routes are public. Tests use this too, so the
     * production auth configuration is what gets tested.
     *
     * @param mcpApiKey optional static bearer key accepted on {@code POST /mcp} only
     *        (for MCP clients, which can't refresh 24h JWTs). Null/empty disables it.
     */
    public static AuthMiddleware createAuthMiddleware(TokenService tokenService, String mcpApiKey) {
        return new AuthMiddleware(
            tokenService,
            Set.of("/health", "/auth/config"),
            Set.of("/auth/register", "/auth/login", "/auth/google", "/auth/logout"),
            Set.of("/books", "/shelves", "/goals", "/auth", "/mcp"),
            mcpApiKey == null ? Map.of() : Map.of("/mcp", mcpApiKey),
            Set.of(PUBLIC_COVER_PATH, PUBLIC_SERIES_BOOK_COVER_PATH)
        );
    }

    /** Login, registration and Google sign-in: 10 attempts per minute per client IP. */
    static final int AUTH_RATE_LIMIT = 10;
    static final long AUTH_RATE_WINDOW_MS = 60_000;

    public static RateLimiter createAuthRateLimiter() {
        return new RateLimiter(AUTH_RATE_LIMIT, AUTH_RATE_WINDOW_MS,
            Set.of("/auth/login", "/auth/register", "/auth/google"));
    }

    /**
     * Cover images are public: {@code <img>} tags can't send a bearer token, book IDs are
     * random UUIDs, and the content is publisher cover art. Only the exact
     * {@code /books/{uuid}/cover} shape matches; everything else under /books stays protected.
     */
    static final java.util.regex.Pattern PUBLIC_COVER_PATH = java.util.regex.Pattern.compile(
        "/books/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/cover");

    /** Same reasoning as {@link #PUBLIC_COVER_PATH}, for known (not yet owned) series books. */
    static final java.util.regex.Pattern PUBLIC_SERIES_BOOK_COVER_PATH = java.util.regex.Pattern.compile(
        "/series-books/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/cover");

    /** Purchase suggestions and known series books. Distinct from /series: the router matches whole segments. */
    public static void addSeriesBookRoutes(Router router, SeriesBookController c) {
        router.addRoute("GET", "/suggestions", c::handleGetSuggestions);
        router.addRoute("GET", "/series/books", c::handleListSeriesBooks);
        router.addRoute("PUT", "/series/books", c::handlePutSeriesBook);
        router.addRoute("DELETE", "/series-books/{id}", c::handleDeleteSeriesBook);
        router.addRoute("GET", "/series-books/{id}/cover", c::handleGetCover);
    }

    /** Series routes; the name is a query parameter because path segments are not URL-decoded. */
    public static void addSeriesRoutes(Router router, SeriesController c) {
        router.addRoute("GET", "/series", c::handleGetSeries);
        router.addRoute("PUT", "/series", c::handleUpdateSeries);
    }

    public static Router createRouter(
        BookController controller,
        BookStatsController statsController,
        BookCsvController csvController,
        ShelfController shelfController,
        McpController mcpController,
        GoalController goalController,
        AuthController authController
    ) {
        Router router = new Router();

        // Health check for cloud load balancers
        router.addRoute("GET", "/health", req ->
            new com.bookshelf.framework.http.HttpResponse(
                200, "OK", java.util.Map.of("Content-Type", "application/json"),
                "{\"status\":\"ok\"}"
            )
        );

        router.addRoute("GET", "/books", controller::handleGetBooks);
        router.addRoute("POST", "/books", controller::handleCreateBook);
        router.addRoute("POST", "/books/re-enrich", controller::handleReEnrich);
        router.addRoute("GET", "/books/stats", statsController::handleGetStats);
        router.addRoute("GET", "/books/export", csvController::handleExportBooks);
        router.addRoute("POST", "/books/import", csvController::handleImportBooks);
        router.addRoute("GET", "/books/{id}", controller::handleGetBook);
        router.addRoute("PUT", "/books/{id}", controller::handleUpdateBook);
        router.addRoute("DELETE", "/books/{id}", controller::handleDeleteBook);
        router.addRoute(
            "GET",
            "/books/isbn/{isbn}",
            controller::handleGetBookByIsbn
        );
        router.addRoute("GET", "/books/{id}/cover", controller::handleGetCover);

        // Shelf routes — static segments registered before {id} params
        router.addRoute("GET", "/shelves", shelfController::handleGetShelves);
        router.addRoute("POST", "/shelves", shelfController::handleCreateShelf);
        router.addRoute(
            "PUT",
            "/shelves/reorder",
            shelfController::handleReorderShelves
        );
        router.addRoute(
            "GET",
            "/shelves/{id}",
            shelfController::handleGetShelf
        );
        router.addRoute(
            "PUT",
            "/shelves/{id}",
            shelfController::handleUpdateShelf
        );
        router.addRoute(
            "DELETE",
            "/shelves/{id}",
            shelfController::handleDeleteShelf
        );
        router.addRoute(
            "POST",
            "/shelves/{id}/books",
            shelfController::handleAddBook
        );
        router.addRoute(
            "PUT",
            "/shelves/{id}/books/reorder",
            shelfController::handleReorderBooks
        );
        router.addRoute(
            "DELETE",
            "/shelves/{id}/books/{bookId}",
            shelfController::handleRemoveBook
        );

        // Goal routes
        router.addRoute("GET", "/goals", goalController::handleGetGoals);
        router.addRoute("POST", "/goals", goalController::handleCreateGoal);
        router.addRoute("GET", "/goals/{year}", goalController::handleGetGoal);
        router.addRoute("PUT", "/goals/{year}", goalController::handleUpdateGoal);
        router.addRoute("DELETE", "/goals/{year}", goalController::handleDeleteGoal);

        // MCP endpoint
        router.addRoute("POST", "/mcp", mcpController::handleMcp);

        // Auth routes
        if (authController != null) {
            router.addRoute("POST", "/auth/register", authController::handleRegister);
            router.addRoute("POST", "/auth/login", authController::handleLogin);
            router.addRoute("POST", "/auth/google", authController::handleGoogleLogin);
            router.addRoute("POST", "/auth/logout", authController::handleLogout);
            router.addRoute("GET", "/auth/config", authController::handleGetAuthConfig);
        }

        return router;
    }
}
