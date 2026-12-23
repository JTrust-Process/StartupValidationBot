package com.startupvalidationbot.radar.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

class TimeLimitTest {
    @Test
    void stopsReadingAServerThatSendsOneByteAtATime() throws Exception {
        var executor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, 0);
            try (var body = exchange.getResponseBody()) {
                while (true) {
                    body.write('a');
                    body.flush();
                    Thread.sleep(50);
                }
            } catch (InterruptedException | IOException done) { /* The reader hung up. */ }
        });
        server.start();
        CountDownLatch readerStopped = new CountDownLatch(1);
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort())).build();
            assertThatThrownBy(() -> TimeLimit.call(Duration.ofMillis(500), () -> {
                try (var body = client.send(request, HttpResponse.BodyHandlers.ofInputStream()).body()) {
                    return body.readNBytes(1_000_000);
                } catch (IOException | InterruptedException error) {
                    throw new IllegalStateException(error);
                } finally {
                    readerStopped.countDown();
                }
            })).isInstanceOf(TimeLimit.Exceeded.class);
            assertThat(readerStopped.await(5, TimeUnit.SECONDS)).as("connection released").isTrue();
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void passesOnResultsAndFailuresAndContainsAStackOverflow() {
        assertThat(TimeLimit.call(Duration.ofSeconds(5), () -> "page")).isEqualTo("page");
        assertThatThrownBy(() -> TimeLimit.call(Duration.ofSeconds(5), () -> { throw new IllegalArgumentException("bad"); }))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TimeLimit.call(Duration.ofSeconds(5), () -> { throw new StackOverflowError(); }))
                .isInstanceOf(IllegalStateException.class);
    }
}
