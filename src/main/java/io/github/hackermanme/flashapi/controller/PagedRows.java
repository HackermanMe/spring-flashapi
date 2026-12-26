package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.export.RowSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.BiFunction;

/** Reads the rows of an application service, which only knows how to return pages. */
final class PagedRows implements RowSource<Object> {

    private static final int PAGE_SIZE = 500;

    private final BiFunction<Pageable, Map<String, String>, Page<?>> service;
    private final Map<String, String> filters;
    private final Sort sort;

    PagedRows(BiFunction<Pageable, Map<String, String>, Page<?>> service, Map<String, String> filters, Sort sort) {
        this.service = service;
        this.filters = filters;
        this.sort = sort;
    }

    @Override
    public long count() {
        return service.apply(PageRequest.of(0, 1, sort), new HashMap<>(filters)).getTotalElements();
    }

    @Override
    public void read(Reader<Object> reader) throws IOException {
        reader.accept(new Iterator<>() {
            private int number;
            private Page<?> page = load(number);
            private Iterator<?> rows = page.iterator();

            @Override
            public boolean hasNext() {
                while (!rows.hasNext() && page.hasNext()) {
                    page = load(++number);
                    rows = page.iterator();
                }
                return rows.hasNext();
            }

            @Override
            public Object next() {
                return rows.next();
            }
        });
    }

    private Page<?> load(int number) {
        return service.apply(PageRequest.of(number, PAGE_SIZE, sort), new HashMap<>(filters));
    }
}
