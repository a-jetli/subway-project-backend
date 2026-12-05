package io.github.ajetli.subway.routing;

import java.util.List;

/**
 * The answer to one trip search: the ways to get there, fewest trains first, and MTA's headline for every
 * closure that forced a different answer, a long wait, or no way at all.
 */
public record TripPlan(List<Journey> journeys, List<String> closuresAvoided) {

    public TripPlan {
        journeys = List.copyOf(journeys);
        closuresAvoided = List.copyOf(closuresAvoided);
    }
}
