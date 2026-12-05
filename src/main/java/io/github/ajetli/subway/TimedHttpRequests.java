package io.github.ajetli.subway;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sends an HTTP request with one timeout covering both headers and body.
 * HttpClient's own request timeout only covers headers, so a server that stalls mid-body would hang.
 */
public final class TimedHttpRequests {

    private TimedHttpRequests() {
    }

    public static <T> HttpResponse<T> sendExpectingOk(
            HttpClient httpClient,
            HttpRequest request,
            HttpResponse.BodyHandler<T> bodyHandler,
            Duration timeout,
            String description) throws IOException, InterruptedException {
        HttpResponse<T> response = send(httpClient, request, bodyHandler, timeout, description);
        if (response.statusCode() != 200) {
            throw new IOException(description + " failed with HTTP status " + response.statusCode());
        }
        return response;
    }

    public static <T> HttpResponse<T> send(
            HttpClient httpClient,
            HttpRequest request,
            HttpResponse.BodyHandler<T> bodyHandler,
            Duration timeout,
            String description) throws IOException, InterruptedException {
        CompletableFuture<HttpResponse<T>> pending = httpClient.sendAsync(request, bodyHandler);
        try {
            return pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new IOException(description + " timed out", e);
        } catch (InterruptedException e) {
            pending.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw new IOException(description + " failed", e.getCause());
        }
    }
}
