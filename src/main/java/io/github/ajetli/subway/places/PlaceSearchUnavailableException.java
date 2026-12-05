package io.github.ajetli.subway.places;

/** Thrown when place search can't answer right now: turned off, busy, or Nominatim failed. */
public class PlaceSearchUnavailableException extends Exception {

    public PlaceSearchUnavailableException(String message) {
        super(message);
    }

    public PlaceSearchUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
