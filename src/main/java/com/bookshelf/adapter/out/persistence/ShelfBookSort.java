package com.bookshelf.adapter.out.persistence;

import com.bookshelf.domain.model.Book;

import java.util.Comparator;

/** Shelf sort orders shared by the in-memory and JDBC shelf repositories. */
final class ShelfBookSort {

    private ShelfBookSort() { }

    /** By purchase date (YYYY-MM-DD); books without one stay last in both directions. */
    static Comparator<Book> byPurchased(boolean desc) {
        Comparator<String> dates = desc ? Comparator.reverseOrder() : Comparator.naturalOrder();
        return Comparator.comparing(Book::getPurchasedAt, Comparator.nullsLast(dates));
    }
}
