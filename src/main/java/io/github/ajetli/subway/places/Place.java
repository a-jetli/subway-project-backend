package io.github.ajetli.subway.places;

/**
 * One place from a search, such as a landmark or street address.
 * Kept to name, full address label, and coordinates to stay inside OpenStreetMap's geocoding safe harbour.
 */
public record Place(String name, String label, double latitude, double longitude) {
}
