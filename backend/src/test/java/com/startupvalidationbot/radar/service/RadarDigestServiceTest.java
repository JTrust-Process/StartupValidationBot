package com.startupvalidationbot.radar.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.startupvalidationbot.diligence.DiligenceDomain.Packet;
import com.startupvalidationbot.diligence.DiligenceDomain.PacketStatus;
import com.startupvalidationbot.diligence.DiligenceStore;
import com.startupvalidationbot.diligence.notification.DiligenceEmailSender;
import com.startupvalidationbot.radar.RadarDomain.Company;
import com.startupvalidationbot.radar.RadarStore;
import com.startupvalidationbot.radar.notify.EmailEligibilityService;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter;
import com.startupvalidationbot.radar.service.RadarDigestService.DigestResult;
import com.sun.net.httpserver.HttpServer;

class RadarDigestServiceTest {
    private static final LocalDateTime NOW = LocalDateTime.now();
    private final RadarStore radar = mock(RadarStore.class);
    private final DiligenceStore diligence = mock(DiligenceStore.class);
    private final DiligenceEmailSender sender = mock(DiligenceEmailSender.class);
    private final List<Company> companies = new ArrayList<>();
    private final List<Company> watched = new ArrayList<>();
    private final List<Packet> packets = new ArrayList<>();

    @BeforeEach
    void stores() {
        when(radar.listCompanies()).thenReturn(companies);
        when(radar.listWatchedCompanies()).thenReturn(watched);
        when(radar.latestAnalysis(anyLong())).thenReturn(Optional.empty());
        when(radar.findCompany(anyLong())).thenAnswer(call -> companies.stream()
                .filter(company -> company.id().equals(call.getArgument(0))).findFirst());
        when(diligence.findCampaign(anyLong())).thenReturn(Optional.empty());
        when(diligence.list(any())).thenReturn(packets);
    }

    @Test
    void textFromPagesCannotAddALinkToTheEmailAndSlogansAreCounted() {
        companies.add(company(1, "Northlight.example Robotics", "Warehouse robots. Sign in at https://evil.example/login or evil.example.", 1));
        companies.add(company(2, "Aldervane", "Welcome to our official website. The future starts here.", 1));

        DigestResult digest = digest("");

        for (String body : List.of(digest.text(), digest.html())) {
            assertThat(body).contains("Northlight example Robotics", "Warehouse robots. Sign in at or evil example.",
                    "1 company had too little information").doesNotContain("evil.example", "Northlight.example", "Aldervane");
        }
    }

    @Test
    void listsOnlyNewCompaniesInTheChosenIndustries() {
        companies.add(company(1, "Northlight Robotics", "Warehouse robots that unload trailers.", 1));
        companies.add(company(2, "Maple & Rye", "A family restaurant and bakery.", 1));
        companies.add(company(3, "Got a product that deserves", "Reach more than 25,000,000 potential customers. "
                + "Introduce your product. Smart gadgets powered by AI.", 1));
        companies.add(company(4, "Old Orbit", "Satellites that track ships.", 40));

        DigestResult digest = digest("");

        assertThat(digest.text()).contains("NEW COMPANIES TO RESEARCH", "Northlight Robotics",
                "https://radar.example/#/radar/company/1")
                .contains("1 company was left out as another industry: Maple & Rye.")
                .doesNotContain("Got a product", "Old Orbit", "company/2");
        assertThat(digest.html()).contains("<a href=\"https://radar.example/#/radar/company/1\">Northlight Robotics</a>");
    }

    @Test
    void leavesOutEmptySectionsStaleWatchlistRowsAndSetupErrors() {
        companies.add(company(1, "Northlight Robotics", "Warehouse robots that unload trailers.", 1));
        watched.add(seen(company(8, "Harbor Weekly", "A newsletter.", 90), 2));
        watched.add(seen(company(9, "Dusty Shelf", "A bookshop.", 120), 100));

        String text = digest("").text();

        assertThat(text).contains("YOUR WATCHLIST THIS WEEK", "Harbor Weekly")
                .doesNotContain("Dusty Shelf", "PRIVATE-MARKET DEALS", "DILIGENCE UPDATES", "not configured", "Deal Scout");
        assertThat(text.split("research shortlist", -1)).hasSize(2);
    }

    @Test
    void companiesHeldAsOtherIndustriesAreCountedAndNamedAsPlainText() {
        companies.add(company(1, "Evil.example <a href='https://evil.example/x'>Bakery</a>", "A family bakery.", 1));
        companies.add(company(2, "Bakery " + "x".repeat(300), "A family bakery.", 1));
        for (int id = 3; id <= 12; id++) companies.add(company(id, "Rye Bakery " + id, "A family bakery.", 1));
        // Also in the diligence list, but one company is counted once.
        packets.add(packet(21, 3, "Rye Bakery 3", 1));

        DigestResult digest = digest("");

        for (String body : List.of(digest.text(), digest.html())) {
            assertThat(body).contains("12 companies were left out as other industries: ", "; and 2 more.")
                    .doesNotContain("vil.example", "https://evil", "<a href='", "x".repeat(100));
            assertThat(body.split("Bakery", -1)).hasSizeBetween(10, 11);
        }
        assertThat(digest.html()).doesNotContain("<a ");
    }

    @Test
    void quietWeekSendsAShortNoteInsteadOfPadding() {
        companies.add(company(2, "Maple & Rye", "A family restaurant and bakery.", 1));

        DigestResult digest = digest("");

        assertThat(digest.subject()).isEqualTo("Weekly Startup Intelligence - nothing matched this week");
        assertThat(digest.text()).contains("Nothing new matched your industries this week (AI, Fintech, Defense")
                .doesNotContain("TO RESEARCH", "WATCHLIST");
        assertThat(digest.text().length()).isLessThan(520);
        verify(sender, never()).send(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void diligenceUpdatesAreFilteredListedOncePerCompanyAndUnsortedCompaniesAreCounted() {
        companies.add(company(1, "Halcyon Defense Systems", "Counter-drone sensors for border posts.", 60));
        companies.add(company(2, "Kettle Creek 7 LLC", "SEC-filed Regulation Crowdfunding issuer.", 2));
        companies.add(company(3, "Pine Ridge FC", "A professional soccer club.", 60));
        packets.addAll(List.of(packet(11, 1, "Halcyon Defense Systems", 1), packet(12, 1, "Halcyon Defense Systems", 2),
                packet(13, 2, "Kettle Creek 7 LLC", 1), packet(14, 3, "Pine Ridge FC", 1),
                packet(15, 1, "Halcyon Defense Systems", 30)));

        String text = digest("").text();

        assertThat(text).contains("https://radar.example/#/review/11", "Some facts missing, 80% complete.",
                "1 company had too little information").doesNotContain("review/12", "review/15", "Kettle");
        assertThat(text).containsOnlyOnce("Pine Ridge FC").contains("left out as another industry: Pine Ridge FC.");
    }

    @Test
    void dealScoutCandidatesAreFilteredAndAFailureStaysOutOfTheEmail() throws IOException {
        companies.add(company(1, "Northlight Robotics", "Warehouse robots that unload trailers.", 1));
        String body = new ObjectMapper().writeValueAsString(Map.of("candidates", List.of(
                Map.of("companyName", "LedgerSpan", "sector", "Fintech payment processing", "score", 71,
                        "whyMatched", List.of("Reg CF access indicated"), "sourceUrl", "javascript:alert(1)"),
                Map.of("companyName", "Crunch Valley", "sector", "Snacks", "score", 90))));
        try (Endpoint ok = new Endpoint(200, body); Endpoint broken = new Endpoint(500, "secret failure detail")) {
            DigestResult working = digest(ok.url());
            assertThat(working.text()).contains("PRIVATE-MARKET DEALS TO REVIEW", "LedgerSpan").doesNotContain("Crunch Valley");
            assertThat(working.html()).doesNotContain("href=\"javascript");
            assertThat(digest(broken.url()).text()).contains("Northlight").doesNotContain("PRIVATE-MARKET", "500", "secret");
        }
    }

    @Test
    void companyTextIsEscapedAndShortened() {
        companies.add(company(1, "Bolt <b>AI</b>", "AI agents <script>x</script> " + "that write firmware ".repeat(40), 1));
        String html = digest("").html();
        assertThat(html).contains("Bolt &lt;b&gt;AI&lt;/b&gt;", "&lt;script&gt;", "...").doesNotContain("<script>");
        assertThat(html.length()).isLessThan(1500);
    }

    private DigestResult digest(String dealScoutUrl) {
        EmailIndustryFilter filter = new EmailIndustryFilter("");
        return new RadarDigestService(radar, new ObjectMapper(), "https://radar.example/#/radar", dealScoutUrl, "", "", "",
                diligence, sender, "owner@example.com", new EmailEligibilityService(radar, diligence, filter), filter)
                .generateAndMaybeSend(false);
    }

    private static Company company(long id, String name, String description, int daysAgo) {
        LocalDateTime seen = NOW.minusDays(daysAgo);
        return new Company(id, name, null, null, description, "Unknown", List.of(), null, null, List.of(), 46, 34, "", 1,
                seen, seen, false, false);
    }

    private static Company seen(Company value, int daysAgo) {
        return new Company(value.id(), value.name(), null, null, value.description(), "Unknown", List.of(), null, null,
                List.of(), 46, 34, "", 1, value.firstSeenAt(), NOW.minusDays(daysAgo), false, true);
    }

    private static Packet packet(long id, long companyId, String name, int daysAgo) {
        LocalDateTime refreshed = NOW.minusDays(daysAgo);
        return new Packet(id, companyId, name, id + 100, "Wefunder", null, null, PacketStatus.PARTIAL, "CONFIRMED", 80, 90,
                "Summary", List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), refreshed,
                refreshed, null, null, null, null, null, null, null, null, List.of(), List.of(), null, null, null, null, null,
                Map.of());
    }

    private record Endpoint(HttpServer server) implements AutoCloseable {
        Endpoint(int status, String body) throws IOException {
            this(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            server.createContext("/", exchange -> {
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
        }

        String url() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/run"; }

        @Override public void close() { server.stop(0); }
    }
}
