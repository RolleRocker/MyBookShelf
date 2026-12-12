package com.bookshelf.domain.service;

import static org.junit.jupiter.api.Assertions.*;

import com.bookshelf.adapter.out.persistence.InMemoryBookRepository;
import com.bookshelf.domain.model.Book;
import com.bookshelf.domain.model.ReadStatus;
import com.bookshelf.domain.port.out.BookEnricher;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BookServiceTest {

    private static final String DUNE_ISBN = "9780441013593";
    private static final String NEUROMANCER_ISBN = "9780441569595";

    /** Records what the service asked to enrich instead of calling Open Library. */
    private static class RecordingEnricher implements BookEnricher {
        final List<String> single = new ArrayList<>();
        final List<List<String>> batches = new ArrayList<>();

        @Override
        public void enrichBookAsync(UUID bookId, String isbn) {
            single.add(isbn);
        }

        @Override
        public int reEnrichAll(List<Book> books) {
            batches.add(books.stream().map(Book::getIsbn).toList());
            return books.size();
        }
    }

    private InMemoryBookRepository repository;
    private RecordingEnricher enricher;
    private BookService service;

    @BeforeEach
    void setUp() {
        repository = new InMemoryBookRepository();
        enricher = new RecordingEnricher();
        service = new BookService(repository, enricher);
    }

    private static Book book(String title, String isbn) {
        Book b = new Book();
        b.setTitle(title);
        b.setAuthor("Author");
        b.setIsbn(isbn);
        b.setReadStatus(ReadStatus.WANT_TO_READ);
        return b;
    }

    private Book enrichedBookInRepository() {
        Book b = service.create(book("Dune", DUNE_ISBN));
        b.setPublisher("Ace");
        b.setPublishDate("1965");
        b.setPageCount(412);
        b.setSubjects(List.of("Science fiction"));
        b.setCoverUrl("https://covers.openlibrary.org/b/id/1.jpg");
        b.setCoverData(new byte[] {1, 2, 3});
        enricher.single.clear();
        return b;
    }

    @Test
    void createWithIsbnQueuesEnrichment() {
        service.create(book("Dune", DUNE_ISBN));
        assertEquals(List.of(DUNE_ISBN), enricher.single);
    }

    @Test
    void createWithoutIsbnDoesNotEnrich() {
        service.create(book("Dune", null));
        assertTrue(enricher.single.isEmpty());
    }

    @Test
    void importBookSavesWithoutEnrichingOneByOne() {
        service.importBook(book("Dune", DUNE_ISBN));
        assertEquals(1, repository.findAll().size());
        assertTrue(enricher.single.isEmpty());
    }

    @Test
    void enrichInBackgroundBatchesOnlyBooksWithIsbn() {
        Book dune = service.importBook(book("Dune", DUNE_ISBN));
        Book noIsbn = service.importBook(book("Untitled", null));
        service.enrichInBackground(List.of(dune, noIsbn));
        assertEquals(List.of(List.of(DUNE_ISBN)), enricher.batches);
    }

    @Test
    void enrichInBackgroundWithNothingToEnrichQueuesNoBatch() {
        service.enrichInBackground(List.of(service.importBook(book("Untitled", null))));
        assertTrue(enricher.batches.isEmpty());
    }

    @Test
    void isbnChangeClearsEnrichedFieldsAndReEnriches() {
        Book b = enrichedBookInRepository();
        b.setIsbn(NEUROMANCER_ISBN);

        service.update(b.getId(), b, DUNE_ISBN, Set.of("isbn"));

        assertNull(b.getPublisher());
        assertNull(b.getPublishDate());
        assertNull(b.getPageCount());
        assertNull(b.getSubjects());
        assertNull(b.getCoverUrl());
        assertNull(b.getCoverData());
        assertEquals(List.of(NEUROMANCER_ISBN), enricher.single);
    }

    @Test
    void isbnChangeKeepsEnrichedFieldsSetInTheSameRequest() {
        Book b = enrichedBookInRepository();
        b.setIsbn(NEUROMANCER_ISBN);
        b.setPublisher("My Publisher");

        service.update(b.getId(), b, DUNE_ISBN, Set.of("isbn", "publisher"));

        assertEquals("My Publisher", b.getPublisher());
        assertNull(b.getPublishDate());
    }

    @Test
    void updateWithSameIsbnKeepsEnrichedFieldsAndDoesNotEnrich() {
        Book b = enrichedBookInRepository();

        service.update(b.getId(), b, DUNE_ISBN, Set.of("isbn", "title"));

        assertEquals("Ace", b.getPublisher());
        assertTrue(enricher.single.isEmpty());
    }

    @Test
    void removingIsbnDoesNotEnrichOrClear() {
        Book b = enrichedBookInRepository();
        b.setIsbn(null);

        service.update(b.getId(), b, DUNE_ISBN, Set.of("isbn"));

        assertEquals("Ace", b.getPublisher());
        assertTrue(enricher.single.isEmpty());
    }

    @Test
    void updateAppliesStatusDatesWhenReadStatusIsInTheRequest() {
        Book b = service.create(book("Dune", null));
        b.setReadStatus(ReadStatus.READING);

        service.update(b.getId(), b, null, Set.of("readStatus"));

        assertEquals(java.time.LocalDate.now().toString(), b.getStartedAt());
    }

    @Test
    void updateLeavesDatesAloneWhenReadStatusIsNotInTheRequest() {
        Book b = service.create(book("Dune", null));
        b.setReadStatus(ReadStatus.READING); // e.g. already reading, only the title changes

        service.update(b.getId(), b, null, Set.of("title"));

        assertNull(b.getStartedAt());
    }

    @Test
    void reEnrichAllQueuesEveryBookWithIsbn() {
        service.importBook(book("Dune", DUNE_ISBN));
        service.importBook(book("Untitled", null));
        service.importBook(book("Neuromancer", NEUROMANCER_ISBN));

        assertEquals(2, service.reEnrichAll());
        assertEquals(1, enricher.batches.size());
        assertEquals(Set.of(DUNE_ISBN, NEUROMANCER_ISBN), Set.copyOf(enricher.batches.get(0)));
    }

    @Test
    void withoutEnricherBooksAreStillCreatedAndUpdated() {
        BookService plain = new BookService(repository, null);
        Book b = plain.create(book("Dune", DUNE_ISBN));
        b.setIsbn(NEUROMANCER_ISBN);
        b.setPublisher("Ace");

        plain.update(b.getId(), b, DUNE_ISBN, Set.of("isbn"));

        assertEquals("Ace", b.getPublisher(), "nothing to re-enrich, so nothing is cleared");
    }

    @Test
    void reEnrichAllWithoutEnricherFailsOnlyWhenThereIsWork() {
        BookService plain = new BookService(repository, null);
        assertEquals(0, plain.reEnrichAll());
        plain.importBook(book("Dune", DUNE_ISBN));
        assertThrows(IllegalStateException.class, plain::reEnrichAll);
    }
}
