package com.startupvalidationbot.diligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.startupvalidationbot.diligence.DiligenceDomain.FinancialPeriod;
import com.startupvalidationbot.diligence.DiligenceDomain.Packet;
import com.startupvalidationbot.diligence.DiligenceStore.PacketDraft;
import com.startupvalidationbot.diligence.notification.DiligenceNotificationService;
import com.startupvalidationbot.diligence.notification.DiligenceNotificationService.SendCounts;
import com.startupvalidationbot.diligence.platform.PlatformOfferingEnricher;
import com.startupvalidationbot.offering.OfferingDomain.MatchStatus;
import com.startupvalidationbot.offering.OfferingDomain.Offering;
import com.startupvalidationbot.offering.OfferingDomain.Status;
import com.startupvalidationbot.offering.OfferingStore;
import com.startupvalidationbot.offering.intake.NativeOfferingDomain;
import com.startupvalidationbot.offering.intake.NativeOfferingIntakeService;
import com.startupvalidationbot.radar.RadarDomain.Company;
import com.startupvalidationbot.radar.RadarDomain.CompanyDetail;
import com.startupvalidationbot.radar.RadarStore;
import com.startupvalidationbot.radar.service.RadarQueryService;

class AutonomousDiligenceServiceTest {
    @Test void missingLaterFinancialRetrievalPreservesPriorProjection() {
        var retained = new FinancialPeriod("PRIOR_FISCAL_YEAR", new BigDecimal("100"), null, null,
                null, null, null, null, null, null, "original", "https://www.sec.gov/original.xml");
        assertThat(AutonomousDiligenceService.mergeFinancials(List.of(retained), List.of())).containsExactly(retained);
    }
    @ParameterizedTest @ValueSource(booleans = { true, false })
    void onlyExplicitLineagePermitsRequestsAndFailuresPreserveSecPacket(boolean explicit) {
        DiligenceStore store = mock(DiligenceStore.class);
        OfferingStore offerings = mock(OfferingStore.class);
        RadarStore radar = mock(RadarStore.class);
        RadarQueryService queries = mock(RadarQueryService.class);
        SecFinancialExtractor financials = mock(SecFinancialExtractor.class);
        EvidenceReconciler reconciler = mock(EvidenceReconciler.class);
        DiligenceNotificationService notifications = mock(DiligenceNotificationService.class);
        PlatformOfferingEnricher platform = mock(PlatformOfferingEnricher.class);
        Offering offering = offering();
        Company company = mock(Company.class);
        Packet packet = mock(Packet.class);
        when(company.id()).thenReturn(7L);
        when(radar.listCompanies()).thenReturn(List.of(company));
        when(offerings.list(null, null, null, null)).thenReturn(List.of(offering));
        when(store.selectOfferings(org.mockito.ArgumentMatchers.eq(25), any())).thenReturn(
                new DiligenceRefreshSelector.Selection(List.of(1L), Map.of()));
        when(offerings.find(1L)).thenReturn(Optional.of(offering));
        when(offerings.facts(1L)).thenReturn(explicit ? Map.of("REVENUEMOSTRECENTFISCALYEAR", "1000",
                "_secCampaign.state", "CONFIRMED", "_secCampaign.url", "https://wefunder.com/acme",
                "_secCampaign.sourceUrl", "https://www.sec.gov/Archives/example.xml") : Map.of("REVENUEMOSTRECENTFISCALYEAR", "1000"));
        when(store.findCampaign(1L)).thenReturn(Optional.empty());
        when(platform.platform()).thenReturn("WEFUNDER");
        when(platform.supports(URI.create("https://wefunder.com/acme"))).thenReturn(true);
        when(platform.enrich(any(), any())).thenThrow(new IllegalStateException("Platform returned HTTP 403"));
        when(financials.extract(any(), any())).thenReturn(List.of(new FinancialPeriod("2025",
                new BigDecimal("1000"), null, null, null, null, null, null, null, null,
                "accession", "https://www.sec.gov/example")));
        when(reconciler.reconcile(any(), any())).thenReturn(List.of());
        when(queries.detail(7L)).thenReturn(new CompanyDetail(company, null, List.of(), List.of(), null, null));
        when(store.savePacket(any(PacketDraft.class))).thenReturn(packet);
        when(notifications.sendPending()).thenReturn(new SendCounts(0, 0));

        var result = new AutonomousDiligenceService(store, offerings, radar, queries, financials, reconciler,
                notifications, List.of(platform), 25).run();

        assertThat(result.packetsPartial()).isEqualTo(1);
        assertThat(result.platformErrors()).isEqualTo(explicit ? 1 : 0);
        assertThat(result.errors()).isEmpty();
        if (explicit) verify(store).markPlatform("WEFUNDER", "DEGRADED", 1, 0, "Platform returned HTTP 403");
        else org.mockito.Mockito.verify(platform, org.mockito.Mockito.never()).enrich(any(), any());
    }

    @Test
    void nativeIntakeRunsBeforeExistingPacketPipelineAndStoredCampaignRemainsUsable() {
        DiligenceStore store = mock(DiligenceStore.class);
        OfferingStore offerings = mock(OfferingStore.class);
        RadarStore radar = mock(RadarStore.class);
        RadarQueryService queries = mock(RadarQueryService.class);
        SecFinancialExtractor financials = mock(SecFinancialExtractor.class);
        EvidenceReconciler reconciler = mock(EvidenceReconciler.class);
        DiligenceNotificationService notifications = mock(DiligenceNotificationService.class);
        NativeOfferingIntakeService nativeIntake = mock(NativeOfferingIntakeService.class);
        Offering offering = offering();
        Company company = mock(Company.class);
        Packet packet = mock(Packet.class);
        DiligenceDomain.PlatformCampaign campaign = mock(DiligenceDomain.PlatformCampaign.class);
        when(nativeIntake.run()).thenReturn(new NativeOfferingDomain.RunResult(1, 1, 1, 0, 1, 0,
                0, 0, 0, 0, 0, 0, 0, 0, List.of(), List.of()));
        when(company.id()).thenReturn(7L);
        when(radar.listCompanies()).thenReturn(List.of(company));
        when(offerings.list(null, null, null, null)).thenReturn(List.of(offering));
        when(store.selectOfferings(org.mockito.ArgumentMatchers.eq(25), any())).thenReturn(
                new DiligenceRefreshSelector.Selection(List.of(1L), Map.of()));
        when(offerings.find(1L)).thenReturn(Optional.of(offering));
        when(offerings.facts(1L)).thenReturn(Map.of("REVENUEMOSTRECENTFISCALYEAR", "1000"));
        when(store.findCampaign(1L)).thenReturn(Optional.of(campaign));
        when(campaign.platform()).thenReturn("REPUBLIC");
        when(campaign.campaignUrl()).thenReturn("https://republic.com/acme");
        when(campaign.campaignUrlConfidence()).thenReturn(95);
        when(campaign.campaignUrlSource()).thenReturn("PUBLIC_CAMPAIGN_URL");
        when(campaign.status()).thenReturn(DiligenceDomain.CampaignStatus.ACTIVE);
        when(campaign.securityType()).thenReturn("SAFE");
        when(campaign.facts()).thenReturn(Map.of("amountRaised", "640000", "_independentPageVerified", "true"));
        when(campaign.lastVerifiedAt()).thenReturn(LocalDateTime.now());
        when(campaign.sourceFingerprint()).thenReturn("native-campaign");
        when(financials.extract(any(), any())).thenReturn(List.of(new FinancialPeriod("2025",
                new BigDecimal("1000"), null, null, null, null, null, null, null, null,
                "accession", "https://www.sec.gov/example")));
        when(reconciler.reconcile(any(), any())).thenReturn(List.of());
        when(queries.detail(7L)).thenReturn(new CompanyDetail(company, null, List.of(), List.of(), null, null));
        when(store.savePacket(any(PacketDraft.class))).thenReturn(packet);
        when(packet.status()).thenReturn(DiligenceDomain.PacketStatus.READY);
        when(notifications.sendPending()).thenReturn(new SendCounts(0, 0));
        when(store.actionablePacketCount()).thenReturn(1);

        var result = new AutonomousDiligenceService(store, offerings, radar, queries, financials, reconciler,
                notifications, List.of(), null, nativeIntake, null, 25).run();

        verify(nativeIntake).run();
        verify(store).savePacket(any(PacketDraft.class));
        assertThat(result.packetsReady()).isEqualTo(1);
        assertThat(result.reviewQueueAfter()).isEqualTo(1);
    }

    @Test
    void oneFailingCompanyDoesNotStopTheOthersOrTheEmails() {
        DiligenceStore store = mock(DiligenceStore.class);
        OfferingStore offerings = mock(OfferingStore.class);
        DiligenceNotificationService notifications = mock(DiligenceNotificationService.class);
        NativeOfferingIntakeService nativeIntake = mock(NativeOfferingIntakeService.class);
        Offering offering = offering();
        when(nativeIntake.run()).thenThrow(new IllegalStateException("bad listing"));
        when(store.selectOfferings(org.mockito.ArgumentMatchers.eq(25), any())).thenReturn(
                new DiligenceRefreshSelector.Selection(List.of(1L, 2L, 3L), Map.of()));
        when(offerings.find(org.mockito.ArgumentMatchers.anyLong())).thenReturn(Optional.of(offering));
        when(offerings.facts(1L)).thenThrow(new StackOverflowError(), new IllegalStateException("bad filing"));
        when(notifications.sendPending()).thenReturn(new SendCounts(2, 0));
        var service = new AutonomousDiligenceService(store, offerings, mock(RadarStore.class), mock(RadarQueryService.class),
                mock(SecFinancialExtractor.class), mock(EvidenceReconciler.class), notifications, List.of(), null,
                nativeIntake, null, 25);

        var result = service.run();

        verify(store).markDiligenceAttempt(3L);
        assertThat(result.emailsSent()).isEqualTo(2);
        assertThat(result.errors()).contains("Offering intake failed: IllegalStateException",
                "Offering 1 could not be processed: StackOverflowError",
                "Offering 2 could not be processed: IllegalStateException");

        service.maxRunTime = java.time.Duration.ZERO;
        result = service.run();
        assertThat(result.offeringsConsidered()).isZero();
        assertThat(result.emailsSent()).isEqualTo(2);
        assertThat(result.refreshDiagnostics()).contains("runTimeLimitDeferred=3");
    }

    private static Offering offering() {
        LocalDateTime now = LocalDateTime.now();
        return new Offering(1, 7L, "Acme", "Acme, Inc.", "0001234567", "Wefunder", "Wefunder Portal LLC",
                "https://wefunder.com/acme", "https://www.sec.gov/example", "accession", "020-1", "C",
                LocalDate.now(), "REG_CF", "Crowd SAFE", new BigDecimal("100"),
                new BigDecimal("100000"), new BigDecimal("1235000"), "$12M cap",
                LocalDate.now().plusDays(30), null, Status.ACTIVE, "TEST",
                MatchStatus.CONFIRMED, 100, "Matched", now, now);
    }
}
