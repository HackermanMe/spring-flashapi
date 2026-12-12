package io.github.hackermanme.flashapi.export;

import java.io.IOException;
import java.util.Iterator;

/** Rows to export, read one at a time while the source keeps its cursor and transaction open. */
public interface RowSource<T> {

    long count();

    void read(Reader<T> reader) throws IOException;

    interface Reader<T> {
        void accept(Iterator<T> rows) throws IOException;
    }
}
