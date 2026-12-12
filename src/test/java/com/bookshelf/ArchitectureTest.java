package com.bookshelf;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Enforces the hexagonal dependency rules from CLAUDE.md by scanning the main sources.
 * Checks import lines and fully-qualified names written inline in code.
 */
class ArchitectureTest {

    private static final Path ROOT = Path.of("src/main/java/com/bookshelf");
    private static final Pattern IMPORT = Pattern.compile("^import\\s+(?:static\\s+)?([\\w.]+)", Pattern.MULTILINE);
    /** Inline fully-qualified names of third-party packages, e.g. org.slf4j.LoggerFactory. */
    private static final Pattern THIRD_PARTY_FQN = Pattern.compile("\\b(?:org|ch|com\\.google|com\\.zaxxer)\\.[a-z]\\w*\\.");

    @Test
    void domainDependsOnNothingButJava() throws IOException {
        List<String> violations = new ArrayList<>();
        forEachSource("domain", (file, src) -> {
            for (String imp : imports(src)) {
                if (!imp.startsWith("java.") && !imp.startsWith("com.bookshelf.domain.")) {
                    violations.add(file + " imports " + imp);
                }
            }
            if (src.contains("com.bookshelf.adapter") || src.contains("com.bookshelf.framework")) {
                violations.add(file + " references adapter/framework by fully-qualified name");
            }
            Matcher m = THIRD_PARTY_FQN.matcher(src);
            if (m.find()) violations.add(file + " references " + m.group() + "* inline");
        });
        assertNoViolations(violations);
    }

    @Test
    void frameworkDependsOnDomainOnlyForTokenService() throws IOException {
        List<String> violations = new ArrayList<>();
        forEachSource("framework", (file, src) -> {
            for (String imp : imports(src)) {
                if (imp.startsWith("com.bookshelf.")
                        && !imp.startsWith("com.bookshelf.framework.")
                        && !imp.equals("com.bookshelf.domain.port.out.TokenService")) {
                    violations.add(file + " imports " + imp);
                }
            }
            if (src.contains("com.bookshelf.adapter")) {
                violations.add(file + " references an adapter by fully-qualified name");
            }
        });
        assertNoViolations(violations);
    }

    @Test
    void inboundAdaptersDoNotDependOnOutboundAdapters() throws IOException {
        List<String> violations = new ArrayList<>();
        forEachSource("adapter/in", (file, src) -> {
            if (src.contains("com.bookshelf.adapter.out")) violations.add(file + " uses adapter.out");
        });
        assertNoViolations(violations);
    }

    @Test
    void outboundAdaptersDoNotDependOnInboundAdaptersOrFramework() throws IOException {
        List<String> violations = new ArrayList<>();
        forEachSource("adapter/out", (file, src) -> {
            if (src.contains("com.bookshelf.adapter.in")) violations.add(file + " uses adapter.in");
            if (src.contains("com.bookshelf.framework")) violations.add(file + " uses framework");
        });
        assertNoViolations(violations);
    }

    @Test
    void onlyTheCompositionRootDependsOnApp() throws IOException {
        List<String> violations = new ArrayList<>();
        forEachSource("", (file, src) -> {
            if (!file.equals(Path.of("App.java")) && imports(src).contains("com.bookshelf.App")) {
                violations.add(file + " imports App");
            }
        });
        assertNoViolations(violations);
    }

    @Test
    void scannerSeesTheSources() throws IOException {
        // Guards against the rules passing vacuously if the source root moves
        List<String> seen = new ArrayList<>();
        forEachSource("domain", (file, src) -> seen.add(file.toString()));
        assertTrue(seen.size() > 5, "expected domain sources under " + ROOT.toAbsolutePath());
    }

    private interface SourceVisitor {
        void visit(Path relativeFile, String source);
    }

    private static void forEachSource(String dir, SourceVisitor visitor) throws IOException {
        try (Stream<Path> files = Files.walk(ROOT.resolve(dir))) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                visitor.visit(ROOT.relativize(p), Files.readString(p));
            }
        }
    }

    private static List<String> imports(String source) {
        List<String> result = new ArrayList<>();
        Matcher m = IMPORT.matcher(source);
        while (m.find()) result.add(m.group(1));
        return result;
    }

    private static void assertNoViolations(List<String> violations) {
        assertTrue(violations.isEmpty(), "Architecture violations:\n  " + String.join("\n  ", violations));
    }
}
