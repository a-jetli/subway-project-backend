package io.github.ajetli.subway.api;

/** A request the server can't answer as asked, like an unknown station. ApiServer sends its message with a 400. */
class BadRequestException extends Exception {

    BadRequestException(String message) {
        super(message);
    }
}
