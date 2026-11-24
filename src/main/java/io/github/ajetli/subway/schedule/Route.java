package io.github.ajetli.subway.schedule;

/** A row of routes.txt. Colors are hex without the #, such as "D82233". */
public record Route(String routeId, String shortName, String longName, String color, String textColor) {
}
