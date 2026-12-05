package io.github.ajetli.subway.schedule;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Hand-picked groups of station complexes that riders treat as one station, even though MTA keeps
 * them as separate complexes with no free transfer (such as 34 St-Penn Station on 7 Av and 8 Av).
 */
public class StationGroups {

    private static final String RESOURCE_PATH = "/station-groups.txt";

    // Each group is a sorted list of two or more complexIds.
    private final List<List<String>> groups;

    private StationGroups(List<List<String>> groups) {
        this.groups = groups;
    }

    /** Loads the curated list from station-groups.txt on the classpath. */
    public static StationGroups loadDefault() {
        try (InputStream file = StationGroups.class.getResourceAsStream(RESOURCE_PATH)) {
            if (file == null) {
                throw new IllegalStateException("station-groups.txt is missing from the resources folder");
            }
            String text = new String(file.readAllBytes(), StandardCharsets.UTF_8);
            return parse(text);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read station-groups.txt: " + e.getMessage(), e);
        }
    }

    public static StationGroups empty() {
        return new StationGroups(List.of());
    }

    /**
     * Parses groups from text: one group per line, complexIds separated by spaces, optional "# comment".
     * Blank lines and comment lines are skipped. Fails loudly if a group has fewer than two complexIds
     * or if any complexId appears more than once.
     */
    public static StationGroups parse(String text) {
        List<List<String>> groups = new ArrayList<>();
        Set<String> seenComplexIds = new HashSet<>();
        String[] lines = text.split("\\R", -1);
        for (int index = 0; index < lines.length; index++) {
            int lineNumber = index + 1;
            String withoutComment = stripComment(lines[index]).trim();
            if (withoutComment.isEmpty()) {
                continue;
            }
            List<String> group = parseGroupLine(withoutComment, lineNumber, seenComplexIds);
            groups.add(group);
        }
        return new StationGroups(List.copyOf(groups));
    }

    private static List<String> parseGroupLine(String line, int lineNumber, Set<String> seenComplexIds) {
        String[] complexIds = line.split("\\s+");
        if (complexIds.length < 2) {
            throw new IllegalArgumentException(
                    "Station group on line " + lineNumber + " needs at least two complexIds: " + line);
        }
        List<String> group = new ArrayList<>();
        for (String complexId : complexIds) {
            if (complexId.contains("+")) {
                throw new IllegalArgumentException(
                        "Complex ID cannot contain '+' on line " + lineNumber + ": " + complexId);
            }
            if (!seenComplexIds.add(complexId)) {
                throw new IllegalArgumentException(
                        "Complex " + complexId + " appears in more than one station group (line " + lineNumber + ")");
            }
            group.add(complexId);
        }
        Collections.sort(group);
        return List.copyOf(group);
    }

    /** Joins complexIds in plain string order with "+", such as "164+318". */
    public static String groupIdOf(List<String> complexIds) {
        List<String> sorted = new ArrayList<>(complexIds);
        Collections.sort(sorted);
        return String.join("+", sorted);
    }

    /** Normalizes a "+"-separated groupId by sorting its complexIds in plain string order. */
    public static String normalizeGroupId(String groupId) {
        String[] parts = groupId.split("\\+", -1);
        List<String> sorted = new ArrayList<>(List.of(parts));
        Collections.sort(sorted);
        return String.join("+", sorted);
    }

    /** Every group, each as a sorted list of two or more complexIds. */
    public List<List<String>> groups() {
        return groups;
    }

    private static String stripComment(String line) {
        int commentAt = line.indexOf('#');
        if (commentAt < 0) {
            return line;
        }
        return line.substring(0, commentAt);
    }
}
