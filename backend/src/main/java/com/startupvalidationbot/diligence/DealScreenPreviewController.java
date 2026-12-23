package com.startupvalidationbot.diligence;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.startupvalidationbot.radar.notify.EmailEligibilityService;

import jakarta.servlet.http.HttpServletRequest;

/** Private, read-only page. It does not exist unless deal-screen.preview-enabled is true, and email never calls it. */
@RestController
@ConditionalOnProperty(name = "deal-screen.preview-enabled", havingValue = "true")
public class DealScreenPreviewController {
    private final DiligenceStore store;
    private final EmailEligibilityService industries;
    private final ZoneId zone;

    public DealScreenPreviewController(DiligenceStore store, EmailEligibilityService industries,
            @Value("${radar.time-zone:America/New_York}") String timeZone) {
        this.store = store;
        this.industries = industries;
        this.zone = ZoneId.of(timeZone);
    }

    @GetMapping("/api/radar/deal-screen")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ResponseEntity<String> preview(HttpServletRequest request) {
        DiligenceController.browserOnly(request);
        LocalDate today = LocalDate.now(zone);
        List<ResearchTriage.Input> stored = store.researchInputs();
        // Closed deals skip the industry lookup. They are counted as closed whatever their industry.
        List<ResearchTriage.Input> kept = stored.stream().filter(input -> DealScreen.closed(input, today)
                || industries.offering(input.packet().radarCompanyId(), input.packet().offeringId()).included()).toList();
        String page = DealScreenPage.render(DealScreen.screen(kept, stored.size() - kept.size(), today));
        return ResponseEntity.ok().contentType(new MediaType(MediaType.TEXT_HTML, java.nio.charset.StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'").body(page);
    }
}
