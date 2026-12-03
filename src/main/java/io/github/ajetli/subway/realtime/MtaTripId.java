package io.github.ajetli.subway.realtime;

import io.github.ajetli.subway.schedule.Direction;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The parts of an MTA trip ID like "066400_G..N14R".
 * startCode "066400" is the start time in hundredths of a minute after midnight (664.00 minutes = 11:04).
 * "G" is a line code, which isn't always the route: Z trains use "J" and W trains use "N".
 * "N" or "S" is the direction. pathCode "14R" names the exact path, and live IDs sometimes leave it out.
 */
record MtaTripId(String startCode, String lineCode, Direction direction, String pathCode) {

    // Most IDs put two dots between the line and direction ("G..N"), some put one ("SI.N03R").
    private static final Pattern FORMAT = Pattern.compile("^(\\d{6})_(.+?)\\.{1,2}([NS])(.*)$");

    static Optional<MtaTripId> parse(String tripId) {
        Matcher matcher = FORMAT.matcher(tripId);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        Direction direction = Direction.NORTH;
        if (matcher.group(3).equals("S")) {
            direction = Direction.SOUTH;
        }
        return Optional.of(new MtaTripId(matcher.group(1), matcher.group(2), direction, matcher.group(4)));
    }

    boolean hasPathCode() {
        return !pathCode.isEmpty();
    }
}
