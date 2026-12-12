package io.github.hackermanme.flashapi.dataimport;

/** Stops the reading of a file that is too long. */
final class TooManyRowsException extends RuntimeException {

    TooManyRowsException(int max) {
        super("The file has more than " + max + " rows");
    }
}
