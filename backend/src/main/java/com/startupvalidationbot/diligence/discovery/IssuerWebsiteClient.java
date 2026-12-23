package com.startupvalidationbot.diligence.discovery;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;
import com.startupvalidationbot.radar.source.PublicSourceUrlPolicy;
import com.startupvalidationbot.radar.source.SourceFetchException;
import com.startupvalidationbot.radar.source.TimeLimit;

/** At most one homepage, with robots checks and same-site HTTPS redirects only. */
@Component
public class IssuerWebsiteClient {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final Duration PAGE_LIMIT = Duration.ofSeconds(30);
    private final Duration limit;
    private long lastRequest;

    public IssuerWebsiteClient() { this(PAGE_LIMIT); }
    IssuerWebsiteClient(Duration limit) { this.limit = limit; }

    /** Reads the page, its robots rules and any redirects within one overall time limit. */
    public String homepage(String website) {
        return TimeLimit.call(limit, () -> read(website));
    }

    private String read(String website) {
        try {
            URI uri = require(website);
            String rules = robots(uri);
            for (int redirects = 0; redirects <= 2; redirects++) {
                if (disallowed(rules, uri.getRawPath())) throw new IllegalStateException("Issuer robots policy disallows homepage inspection");
                HttpResponse<InputStream> response = request(uri);
                try (InputStream input = response.body()) {
                    if (response.statusCode() >= 300 && response.statusCode() < 400) {
                        URI next = require(uri.resolve(response.headers().firstValue("Location").orElseThrow()).toString());
                        if (!sameSite(uri, next)) throw new IllegalStateException("Issuer cross-host redirect not followed");
                        if (!next.getHost().equalsIgnoreCase(uri.getHost())) rules = robots(next);
                        uri = next;
                        continue;
                    }
                    if (response.statusCode() != 200) throw new IllegalStateException("Issuer homepage HTTP " + response.statusCode());
                    if (!response.headers().firstValue("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT).contains("text/html")) throw new IllegalStateException("Issuer homepage is not HTML");
                    String html = body(input, 1_000_000);
                    if (html.matches("(?is).*(verify you are human|checking your browser|cf-chl-|captcha|access denied).*")) throw new IllegalStateException("Issuer browser verification; no bypass attempted");
                    return html;
                }
            }
            throw new IllegalStateException("Issuer redirect bound reached");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("Issuer inspection interrupted", error);
        } catch (java.io.IOException | SourceFetchException error) {
            throw new IllegalStateException("Issuer public homepage unavailable", error);
        }
    }

    /** Returns the site's robots rules, empty when it has none. */
    private String robots(URI page) throws java.io.IOException, InterruptedException, SourceFetchException {
        URI uri = page.resolve("/robots.txt");
        for (int redirects = 0; redirects <= 1; redirects++) {
            HttpResponse<InputStream> response = request(uri);
            try (InputStream input = response.body()) {
                if (response.statusCode() == 404) return "";
                if (response.statusCode() == 200) return body(input, 64_000);
                if (response.statusCode() < 300 || response.statusCode() >= 400) break;
                URI next = require(uri.resolve(response.headers().firstValue("Location").orElseThrow()).toString());
                if (!sameSite(uri, next)) break;
                uri = next;
            }
        }
        throw new IllegalStateException("Issuer robots policy unavailable");
    }

    /** "acme.com" and "www.acme.com" are one site; most companies redirect one to the other. */
    static boolean sameSite(URI left, URI right) {
        return site(left).equals(site(right));
    }
    private static String site(URI uri) { return uri.getHost().toLowerCase(java.util.Locale.ROOT).replaceFirst("^www\\.", ""); }

    public static boolean disallowed(String robots, String path) {
        return RobotsRules.disallowed(robots, path);
    }
    synchronized HttpResponse<InputStream> request(URI uri) throws java.io.IOException, InterruptedException, SourceFetchException {
        require(uri.toString());
        long delay = 1000 - (System.currentTimeMillis() - lastRequest);
        if (delay > 0) Thread.sleep(delay);
        lastRequest = System.currentTimeMillis();
        return client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "StartupIntelligence/1.2B public offering research")
                .header("Accept", "text/html,text/plain").GET().build(), HttpResponse.BodyHandlers.ofInputStream());
    }
    URI require(String value) throws SourceFetchException, java.io.IOException {
        URI uri = PublicSourceUrlPolicy.requirePublicHttpUrl(value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getPort() != -1 || uri.getFragment() != null) throw new SourceFetchException("Issuer URL must use public HTTPS without custom ports or fragments");
        for (var address : java.net.InetAddress.getAllByName(uri.getHost())) {
            byte[] bytes = address.getAddress();
            if (bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc || bytes.length == 4 && ((bytes[0] & 255) == 0 || (bytes[0] & 255) == 100 && (bytes[1] & 255) >= 64 && (bytes[1] & 255) <= 127)) throw new SourceFetchException("Issuer URL resolves to a non-public address");
        }
        return uri;
    }
    private static String body(InputStream input, int bound) throws java.io.IOException {
        byte[] bytes = input.readNBytes(bound + 1);
        if (bytes.length > bound) throw new IllegalStateException("Issuer response exceeds inspection bound");
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }
}
