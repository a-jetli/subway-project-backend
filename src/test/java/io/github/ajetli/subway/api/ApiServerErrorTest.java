package io.github.ajetli.subway.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import io.github.ajetli.subway.DatabaseConfig;
import io.github.ajetli.subway.StderrCapture;
import io.github.ajetli.subway.places.Place;
import io.github.ajetli.subway.places.PlaceSearch;
import io.github.ajetli.subway.realtime.LivePositionStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;

class ApiServerErrorTest {

    @Test
    void interruptedPlaceSearchRestoresTheInterruptFlag() throws Exception {
        PlaceSearch interruptedSearch = new PlaceSearch(null, null) {
            @Override
            public List<Place> search(String text) throws InterruptedException {
                throw new InterruptedException("Place search interrupted");
            }
        };
        ApiServer server = new ApiServer(0, () -> null, null, null, null, interruptedSearch, "*");
        TestExchange exchange = new TestExchange("/api/places?q=park", new ByteArrayOutputStream());
        try (StderrCapture log = new StderrCapture()) {
            server.handle(exchange);

            assertEquals(500, exchange.getResponseCode());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
            server.stop();
        }
    }

    // TestExchange writes to memory. Over a real socket, an interrupt flag set before the reply
    // makes the JDK server close the connection with nothing sent.
    @Test
    void interruptedPlaceSearchStillSends500OverARealConnection() throws Exception {
        PlaceSearch interruptedSearch = new PlaceSearch(null, null) {
            @Override
            public List<Place> search(String text) throws InterruptedException {
                throw new InterruptedException("Place search interrupted");
            }
        };
        ApiServer server = new ApiServer(0, () -> null, null, null, null, interruptedSearch, "*");
        server.start();
        try (StderrCapture log = new StderrCapture();
             HttpClient client = HttpClient.newHttpClient()) {
            URI uri = URI.create("http://localhost:" + server.port() + "/api/places?q=park");
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(uri).GET().build(), HttpResponse.BodyHandlers.ofString());

            assertEquals(500, response.statusCode());
        } finally {
            server.stop();
        }
    }

    @Test
    void aFailureBeforeHeadersSends500AndLogsTheStackTrace() throws Exception {
        TestExchange exchange = new TestExchange("/api/routes", new ByteArrayOutputStream());

        String log = handle(exchange);

        assertEquals(500, exchange.getResponseCode());
        assertEquals(1, exchange.headersSent);
        assertTrue(exchange.closed);
        assertTrue(log.contains("java.lang.IllegalStateException: Schedule unavailable"));
        assertTrue(log.contains("at io.github.ajetli.subway.api.ApiServerErrorTest"));
    }

    @Test
    void aFailureAfterHeadersDoesNotSendAnotherResponse() throws Exception {
        OutputStream brokenConnection = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("Connection closed");
            }
        };
        TestExchange exchange = new TestExchange("/unknown", brokenConnection);

        String log = handle(exchange);

        assertEquals(404, exchange.getResponseCode());
        assertEquals(1, exchange.headersSent);
        assertTrue(exchange.closed);
        assertTrue(log.contains("java.io.IOException: Connection closed"));
        assertTrue(log.contains("at io.github.ajetli.subway.api.ApiServerErrorTest"));
    }

    private String handle(TestExchange exchange) throws Exception {
        LivePositionStore positionStore = new LivePositionStore(DatabaseConfig.fromEnvironment(System.getenv()));
        ApiServer server = new ApiServer(0, () -> {
            throw new IllegalStateException("Schedule unavailable");
        }, null, positionStore, null, null, "*");
        StderrCapture log = new StderrCapture();
        try (log) {
            server.handle(exchange);
        } finally {
            server.stop();
        }
        return log.text();
    }

    private static class TestExchange extends HttpExchange {
        private final Headers responseHeaders = new Headers();
        private final URI requestUri;
        private final OutputStream responseBody;
        private int responseCode = -1;
        private int headersSent;
        private boolean closed;

        TestExchange(String path, OutputStream responseBody) {
            this.requestUri = URI.create(path);
            this.responseBody = responseBody;
        }

        @Override
        public Headers getRequestHeaders() {
            return new Headers();
        }

        @Override
        public Headers getResponseHeaders() {
            return responseHeaders;
        }

        @Override
        public URI getRequestURI() {
            return requestUri;
        }

        @Override
        public String getRequestMethod() {
            return "GET";
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public OutputStream getResponseBody() {
            return responseBody;
        }

        @Override
        public void sendResponseHeaders(int status, long length) throws IOException {
            headersSent++;
            if (responseCode != -1) {
                throw new IOException("Headers already sent");
            }
            responseCode = status;
        }

        @Override
        public int getResponseCode() {
            return responseCode;
        }

        @Override
        public HttpContext getHttpContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public InputStream getRequestBody() {
            throw new UnsupportedOperationException();
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            throw new UnsupportedOperationException();
        }

        @Override
        public InetSocketAddress getLocalAddress() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getProtocol() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object getAttribute(String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setAttribute(String name, Object value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setStreams(InputStream input, OutputStream output) {
            throw new UnsupportedOperationException();
        }

        @Override
        public HttpPrincipal getPrincipal() {
            throw new UnsupportedOperationException();
        }
    }
}
