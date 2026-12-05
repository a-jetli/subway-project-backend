package io.github.ajetli.subway.schedule;

/** One point along a track shape from shapes.txt, ordered by sequence. */
public record ShapePoint(int sequence, double latitude, double longitude) {
}
