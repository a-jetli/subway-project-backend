package io.github.ajetli.subway;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TestHttpServer implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final CountDownLatch release;

    public TestHttpServer(HttpHandler handler) throws IOException {
        this(handler, new CountDownLatch(1));
    }

    private TestHttpServer(HttpHandler handler, CountDownLatch release) throws IOException {
        this.release = release;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", handler);
        server.start();
    }

    public static TestHttpServer stalledBody(String stalledPath) throws IOException {
        CountDownLatch release = new CountDownLatch(1);
        return new TestHttpServer(exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write(new byte[1]);
                exchange.getResponseBody().flush();
                if (stalledPath == null || exchange.getRequestURI().getPath().equals(stalledPath)) {
                    await(release);
                } else {
                    exchange.getResponseBody().write(new byte[99]);
                }
            }
        }, release);
    }

    public URI url() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static void await(CountDownLatch release) {
        try {
            release.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        release.countDown();
        server.stop(0);
        executor.shutdownNow();
        executor.close();
    }
}
