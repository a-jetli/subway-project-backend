package io.github.ajetli.subway.places;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.http.HttpClient;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NominatimClientTest {

    private FakeNominatimServer server;
    private HttpClient httpClient;
    private NominatimClient client;

    @BeforeEach
    void startServer() throws Exception {
        server = new FakeNominatimServer();
        httpClient = HttpClient.newHttpClient();
        client = new NominatimClient(httpClient, server.baseUrl());
    }

    @AfterEach
    void stopServer() {
        httpClient.close();
        server.close();
    }

    @Test
    void sendsEncodedQueryWithFixedParametersAndUserAgent() throws Exception {
        server.respondWith(200, "[]");

        List<Place> places = client.search("350 5th Ave & 34th St");

        assertEquals(List.of(), places);
        assertEquals(1, server.requestCount());
        FakeNominatimServer.RecordedRequest request = server.requests().getFirst();
        assertEquals("/search", request.path());
        assertEquals(
                "q=350+5th+Ave+%26+34th+St&format=jsonv2&viewbox=-74.27,40.92,-73.73,40.50&bounded=1&countrycodes=us&limit=5",
                request.rawQuery());
        assertEquals("subway-project-backend/0.1 (NYC subway trip planner)", request.userAgent());
    }

    @Test
    void parsesNameDisplayNameAndStringCoordinates() throws Exception {
        server.respondWith(200, """
                [
                  {
                    "name": "Empire State Building",
                    "display_name": "Empire State Building, 350, 5th Avenue, Midtown, Manhattan, New York, 10118, United States",
                    "lat": "40.7484405",
                    "lon": "-73.9856644",
                    "category": "tourism",
                    "type": "attraction"
                  }
                ]
                """);

        List<Place> places = client.search("empire state building");

        Place expected = new Place(
                "Empire State Building",
                "Empire State Building, 350, 5th Avenue, Midtown, Manhattan, New York, 10118, United States",
                40.7484405,
                -73.9856644);
        assertEquals(List.of(expected), places);
    }

    @Test
    void usesFirstPartOfDisplayNameWhenNameIsEmptyOrMissing() throws Exception {
        server.respondWith(200, """
                [
                  {
                    "name": "",
                    "display_name": "350 5th Avenue, Midtown, Manhattan, New York",
                    "lat": "40.74844",
                    "lon": "-73.98566"
                  },
                  {
                    "display_name": "Brooklyn Bridge, New York, United States",
                    "lat": "40.70609",
                    "lon": "-73.99686"
                  },
                  {
                    "name": null,
                    "display_name": "Central Park",
                    "lat": "40.78255",
                    "lon": "-73.96558"
                  }
                ]
                """);

        List<Place> places = client.search("nyc");

        assertEquals(3, places.size());
        assertEquals("350 5th Avenue", places.get(0).name());
        assertEquals("Brooklyn Bridge", places.get(1).name());
        assertEquals("Central Park", places.get(2).name());
    }

    @Test
    void aPlainAddressIsNamedByHouseNumberAndStreet() throws Exception {
        // Nominatim's real format for an unnamed building: the house number is its own part of display_name.
        server.respondWith(200, """
                [
                  {
                    "name": "",
                    "display_name": "200, Water Street, Seaport, Manhattan, New York County, New York, 10038, United States",
                    "lat": "40.7074203",
                    "lon": "-74.0047645"
                  },
                  {
                    "name": "",
                    "display_name": "45-12, 30th Avenue, Astoria, Queens, New York, 11103, United States",
                    "lat": "40.76",
                    "lon": "-73.91"
                  }
                ]
                """);

        List<Place> places = client.search("water street");

        assertEquals("200 Water Street", places.get(0).name());
        assertEquals("45-12 30th Avenue", places.get(1).name());
    }

    @Test
    void non200StatusThrowsIOExceptionWithStatusInMessage() {
        server.respondWith(500, "server error");

        IOException error = assertThrows(IOException.class, () -> client.search("empire state building"));

        assertTrue(error.getMessage().contains("500"), "Expected status 500 in message: " + error.getMessage());
    }
}
