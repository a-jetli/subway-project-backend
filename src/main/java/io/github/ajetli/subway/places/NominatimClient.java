package io.github.ajetli.subway.places;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Looks up place names and addresses in the NYC area using OpenStreetMap's Nominatim search API.
 */
public class NominatimClient {

    // Nominatim blocks default library User-Agents, so we identify this app without personal contact details.
    private static final String USER_AGENT = "subway-project-backend/0.1 (NYC subway trip planner)";
    // Viewbox bounds results to the NYC subway area; bounded=1 drops anything outside it.
    private static final String FIXED_PARAMS =
            "&format=jsonv2&viewbox=-74.27,40.92,-73.73,40.50&bounded=1&countrycodes=us&limit=5";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient httpClient;
    private final String searchEndpoint;

    public NominatimClient(HttpClient httpClient, URI baseUrl) {
        this.httpClient = httpClient;
        String base = baseUrl.toString();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.searchEndpoint = base + "/search";
    }

    public List<Place> search(String query) throws IOException, InterruptedException {
        URI requestUri = searchUri(query);
        HttpRequest request = HttpRequest.newBuilder(requestUri)
                .timeout(REQUEST_TIMEOUT)
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        HttpResponse<String> response = sendRequest(request);
        if (response.statusCode() != 200) {
            throw new IOException("Nominatim search failed with HTTP status " + response.statusCode());
        }
        return parsePlaces(response.body());
    }

    private URI searchUri(String query) {
        String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8);
        return URI.create(searchEndpoint + "?q=" + encodedQuery + FIXED_PARAMS);
    }

    private HttpResponse<String> sendRequest(HttpRequest request) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<String>> pending =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            return pending.get(REQUEST_TIMEOUT.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new IOException("Nominatim search timed out", e);
        } catch (InterruptedException e) {
            pending.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw new IOException("Nominatim search failed", e.getCause());
        }
    }

    private static List<Place> parsePlaces(String json) throws IOException {
        JsonNode results;
        try {
            results = JSON.readTree(json);
        } catch (JacksonException e) {
            throw new IOException("Nominatim returned invalid JSON", e);
        }
        if (!results.isArray()) {
            throw new IOException("Nominatim response was not a JSON array");
        }
        List<Place> places = new ArrayList<>();
        for (JsonNode item : results) {
            places.add(parsePlace(item));
        }
        return places;
    }

    // Keep only name, address label, and coordinates; OpenStreetMap's share-alike safe harbour covers nothing else.
    private static Place parsePlace(JsonNode item) throws IOException {
        String label = stringField(item, "display_name");
        String name = shortName(item, label);
        double latitude = parseCoordinate(item, "lat");
        double longitude = parseCoordinate(item, "lon");
        return new Place(name, label, latitude, longitude);
    }

    private static String shortName(JsonNode item, String label) {
        String name = stringField(item, "name").trim();
        if (!name.isEmpty()) {
            return name;
        }
        return nameFromLabel(label);
    }

    /**
     * The label's first part, like "Duane Reade". A plain address starts with its house number as its own part
     * ("200, Water Street, ..."), so then the street goes with it: "200 Water Street". Queens numbers have a dash ("45-12").
     */
    private static String nameFromLabel(String label) {
        String[] parts = label.split(",");
        String first = parts[0].trim();
        boolean startsWithHouseNumber = !first.isEmpty() && Character.isDigit(first.charAt(0)) && !first.contains(" ");
        if (startsWithHouseNumber && parts.length > 1) {
            String street = parts[1].trim();
            return first + " " + street;
        }
        return first;
    }

    private static String stringField(JsonNode item, String fieldName) {
        JsonNode node = item.path(fieldName);
        if (node.isString()) {
            return node.asString();
        }
        return "";
    }

    private static double parseCoordinate(JsonNode item, String fieldName) throws IOException {
        JsonNode node = item.path(fieldName);
        if (!node.isString()) {
            throw new IOException("Nominatim result is missing string coordinate " + fieldName);
        }
        String rawValue = node.asString();
        try {
            double coordinate = Double.parseDouble(rawValue);
            if (!Double.isFinite(coordinate)) {
                throw new IOException("Nominatim coordinate " + fieldName + " is not finite: " + rawValue);
            }
            return coordinate;
        } catch (NumberFormatException e) {
            throw new IOException("Nominatim coordinate " + fieldName + " is not a number: " + rawValue, e);
        }
    }
}
