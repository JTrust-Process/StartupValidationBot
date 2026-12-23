package com.startupvalidationbot.diligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockCookie;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import com.startupvalidationbot.diligence.DiligenceDomain.FinancialPeriod;
import com.startupvalidationbot.diligence.DiligenceDomain.PacketStatus;
import com.startupvalidationbot.diligence.DiligenceStore.PacketDraft;
import com.startupvalidationbot.offering.OfferingDomain.Candidate;
import com.startupvalidationbot.offering.OfferingDomain.Match;
import com.startupvalidationbot.offering.OfferingDomain.MatchStatus;
import com.startupvalidationbot.offering.OfferingStore;
import com.startupvalidationbot.radar.auth.RadarAdminSessionStore;
import com.startupvalidationbot.radar.auth.RadarBrowserAuthService;

/** Every company and figure here is made up. */
@SpringBootTest(properties = { "deal-screen.preview-enabled=true", "radar.run-token=test-worker-token",
        "radar.auth.browser-origin=https://radar.example", "radar.auth.secure-cookie=false" })
@AutoConfigureMockMvc
@Transactional
class DealScreenPreviewIntegrationTest {
    private static final String PATH = "/api/radar/deal-screen";
    @Autowired MockMvc mockMvc;
    @Autowired RadarAdminSessionStore sessions;
    @Autowired DiligenceStore store;
    @Autowired OfferingStore offerings;
    @Autowired JdbcTemplate jdbc;

    @Test void onlyASignedInBrowserCanOpenIt() throws Exception {
        mockMvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(PATH).header("Authorization", "Bearer test-worker-token")).andExpect(status().isForbidden());
        mockMvc.perform(get(PATH).cookie(session())).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/html")).andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test void showsStoredDealsInTheOwnersIndustriesWithoutChangingAnything() throws Exception {
        save(1, "Orbit Example", "Builds satellites and launch vehicles for space missions", LocalDate.now().plusDays(60));
        save(2, "Corner Example", "Neighborhood pizza restaurant", LocalDate.now().plusDays(60));
        save(3, "Closed Example", "Builds satellites and launch vehicles for space missions", LocalDate.now().minusDays(2));
        var before = counts();
        String page = mockMvc.perform(get(PATH).cookie(session())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Orbit Example", "Not enough information (1)", "Left out: 1 closed, 1 outside your industries, 0 matched")
                .doesNotContain("Corner Example", "Closed Example");
        assertThat(counts()).isEqualTo(before);
    }

    private List<Integer> counts() {
        return List.of("radar_diligence_packets", "radar_diligence_evidence", "radar_diligence_financials", "radar_offerings",
                "radar_job_runs", "radar_notification_events").stream()
                .map(table -> jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class)).toList();
    }

    private MockCookie session() {
        return new MockCookie(RadarBrowserAuthService.COOKIE_NAME, sessions.issue(Duration.ofMinutes(5)).token());
    }

    private void save(int number, String name, String description, LocalDate deadline) {
        LocalDateTime now = LocalDateTime.now();
        String domain = "deal-screen-" + number + ".example", accession = String.format("%010d-26-000001", number);
        jdbc.update("""
                INSERT INTO radar_companies (name,normalized_name,domain,website_url,description,sector,categories_json,
                  aliases_json,radar_score,personal_score,score_reasoning,source_count,first_seen_at,last_seen_at,ignored,
                  accelerator,accelerator_batch,created_at,updated_at)
                VALUES (?,?,?,?,?,'','[]','[]',0,0,'',0,?,?,false,'','',?,?)
                """, name, name.toLowerCase(), domain, "https://" + domain, description, now, now, now, now);
        long companyId = jdbc.queryForObject("SELECT id FROM radar_companies WHERE domain=?", Long.class, domain);
        String filing = "https://www.sec.gov/example-" + number;
        long offeringId = offerings.upsert(new Candidate(name, String.format("%010d", number), "https://" + domain, "Wefunder",
                "Wefunder Portal LLC", null, "https://wefunder.com/deal-screen-" + number, filing, accession, "020-" + number, "C",
                LocalDate.now(), "Crowd SAFE", new BigDecimal("100"), new BigDecimal("100000"), new BigDecimal("1235000"), null, deadline,
                null, "TEST", Map.of()), new Match(companyId, MatchStatus.CONFIRMED, 100, "matched")).offering().id();
        store.savePacket(new PacketDraft(companyId, offeringId, PacketStatus.READY, "CONFIRMED", 90, 95, "", List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), "deal-screen-" + number, List.of(), List.of(
                        period("MOST_RECENT_FISCAL_YEAR", "500000", "-100000", accession, filing),
                        period("PRIOR_FISCAL_YEAR", "200000", "-300000", accession, filing))));
    }

    private static FinancialPeriod period(String label, String revenue, String income, String accession, String url) {
        return new FinancialPeriod(label, new BigDecimal(revenue), null, new BigDecimal(income), new BigDecimal("900000"), null, null,
                BigDecimal.ZERO, BigDecimal.ZERO, null, accession, url);
    }
}
