package io.github.ajetli.subway.schedule;

/**
 * A row of transfers.txt: a rider can change trains from one station to another (or within the same one)
 * and needs at least this long to do it. Every MTA row is GTFS transfer_type 2, "needs a minimum time",
 * so the type isn't stored.
 */
public record Transfer(String fromStopId, String toStopId, int minTransferSeconds) {
}
