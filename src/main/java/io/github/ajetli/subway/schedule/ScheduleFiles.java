package io.github.ajetli.subway.schedule;

import java.nio.file.Path;

/** One download of everything a Schedule is built from: MTA's schedule zip and its stations file. */
public record ScheduleFiles(Path zipFile, Path stationsFile) {
}
