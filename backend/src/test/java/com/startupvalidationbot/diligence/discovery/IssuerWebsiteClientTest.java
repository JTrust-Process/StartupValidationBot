package com.startupvalidationbot.diligence.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.startupvalidationbot.radar.source.TimeLimit;

class IssuerWebsiteClientTest {
    private record Reply(int status, String header, String body) { }

    /** Serves fixed replies without DNS or network. */
    private static final class FakeClient extends IssuerWebsiteClient {
        private final Map<String, Reply> replies;
        private final List<String> requested = new ArrayList<>();

        FakeClient(Map<String, Reply> replies) { this.replies = replies; }

        @Override URI require(String value) { return URI.create(value); }

        @Override
        @SuppressWarnings("unchecked")
        HttpResponse<InputStream> request(URI uri) {
            requested.add(uri.toString());
            Reply reply = replies.getOrDefault(uri.toString(), new Reply(404, "", ""));
            HttpResponse<InputStream> response = mock(HttpResponse.class);
            when(response.statusCode()).thenReturn(reply.status());
            when(response.body()).thenReturn(new ByteArrayInputStream(reply.body().getBytes()));
            String name = reply.status() / 100 == 3 ? "Location" : "Content-Type";
            when(response.headers()).thenReturn(HttpHeaders.of(Map.of(name, List.of(reply.header())), (key, value) -> true));
            return response;
        }
    }

    @Test
    void followsTheWwwRedirectAndObeysTheRobotsRulesOfTheNewHost() {
        Map<String, Reply> site = Map.of(
                "https://acme.example/robots.txt", new Reply(301, "https://www.acme.example/robots.txt", ""),
                "https://www.acme.example/robots.txt", new Reply(200, "text/plain", "User-agent: *\nDisallow: /private"),
                "https://acme.example/", new Reply(301, "https://www.acme.example/", ""),
                "https://www.acme.example/", new Reply(200, "text/html", "<h1>Acme</h1>"));
        assertThat(new FakeClient(site).homepage("https://acme.example/")).isEqualTo("<h1>Acme</h1>");

        FakeClient blocked = new FakeClient(Map.of(
                "https://acme.example/", new Reply(301, "https://www.acme.example/", ""),
                "https://www.acme.example/robots.txt", new Reply(200, "text/plain", "User-agent: *\nDisallow: /")));
        assertThatThrownBy(() -> blocked.homepage("https://acme.example/")).hasMessageContaining("robots policy disallows");
        assertThat(blocked.requested).doesNotContain("https://www.acme.example/");
    }

    @Test
    void doesNotFollowARedirectToAnotherSite() {
        FakeClient client = new FakeClient(Map.of("https://acme.example/", new Reply(302, "https://other.example/", "")));
        assertThatThrownBy(() -> client.homepage("https://acme.example/")).hasMessageContaining("cross-host");
        assertThat(client.requested).noneMatch(url -> url.contains("other.example"));
    }

    @Test
    void oneLimitCoversTheWholePage() {
        IssuerWebsiteClient slow = new IssuerWebsiteClient(Duration.ofMillis(300)) {
            @Override URI require(String value) { return URI.create(value); }
            @Override HttpResponse<InputStream> request(URI uri) throws InterruptedException {
                Thread.sleep(60_000);
                throw new AssertionError("should have been stopped");
            }
        };
        assertThatThrownBy(() -> slow.homepage("https://acme.example/")).isInstanceOf(TimeLimit.Exceeded.class);
    }
}
