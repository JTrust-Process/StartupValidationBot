package com.startupvalidationbot.diligence.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.startupvalidationbot.diligence.DiligenceDomain.Packet;
import com.startupvalidationbot.diligence.DiligenceDomain.CampaignStatus;
import com.startupvalidationbot.diligence.DiligenceDomain.PacketStatus;
import com.startupvalidationbot.diligence.DiligenceDomain.PlatformCampaign;
import com.startupvalidationbot.diligence.DiligenceStore;
import com.startupvalidationbot.offering.OfferingDomain.MatchStatus;
import com.startupvalidationbot.offering.OfferingDomain.Offering;
import com.startupvalidationbot.offering.OfferingDomain.Status;
import com.startupvalidationbot.radar.ContentHash;
import com.startupvalidationbot.radar.notify.EmailEligibilityService;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter.Decision;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter.Outcome;

class DiligenceNotificationServiceTest {
    @Test void historicalParserBackfillNeverQueuesNewConfirmedNotice() {
        DiligenceStore store = mock(DiligenceStore.class);
        var service = new DiligenceNotificationService(store, mock(DiligenceEmailSender.class),
                "owner@example.com", "https://radar.example/#/radar", allCompanies());
        assertThat(service.queueNewConfirmed(offering(Status.POSSIBLY_ACTIVE, MatchStatus.CONFIRMED),
                offering(Status.ACTIVE, MatchStatus.CONFIRMED), packet())).isFalse();
        verifyNoInteractions(store);
    }

    @Test void newlyResolvedIdentityStillQualifiesForConfirmedNotice() {
        DiligenceStore store = mock(DiligenceStore.class);
        var service = new DiligenceNotificationService(store, mock(DiligenceEmailSender.class),
                "owner@example.com", "https://radar.example/#/radar", allCompanies());
        when(store.queueNotification(anyString(), anyString(), eq(42L), anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(true);
        assertThat(service.queueNewConfirmed(offering(Status.POSSIBLY_ACTIVE, MatchStatus.LIKELY),
                offering(Status.ACTIVE, MatchStatus.CONFIRMED), packet())).isTrue();
    }
    @Test
    void missingRecipientDoesNotAttemptOrConsumeQueuedEmailEvents() {
        DiligenceStore store = mock(DiligenceStore.class);
        DiligenceEmailSender sender = mock(DiligenceEmailSender.class);
        when(sender.configured()).thenReturn(true);
        DiligenceNotificationService service = new DiligenceNotificationService(store, sender, "", "https://radar.example/#/radar", allCompanies());

        assertThat(service.configured()).isFalse();
        assertThat(service.sendPending()).isEqualTo(new DiligenceNotificationService.SendCounts(0, 0));
        verifyNoInteractions(store);
    }

    @Test
    void newConfirmedNotificationRequiresConfirmedAndActiveForEveryLifecycleCombination() {
        Packet packet = packet();
        for (Status status : Status.values()) {
            for (MatchStatus matchStatus : MatchStatus.values()) {
                DiligenceStore store = mock(DiligenceStore.class);
                DiligenceEmailSender sender = mock(DiligenceEmailSender.class);
                DiligenceNotificationService service = new DiligenceNotificationService(store, sender,
                        "owner@example.com", "https://radar.example/#/radar", allCompanies());
                boolean expected = status == Status.ACTIVE && matchStatus == MatchStatus.CONFIRMED;
                when(store.queueNotification(anyString(), anyString(), eq(42L), anyString(), anyString(),
                        anyString(), anyString(), anyString())).thenReturn(true);

                assertThat(service.queueNewConfirmed(offering(status, matchStatus), packet)).isEqualTo(expected);

                if (expected) verify(store).queueNotification(anyString(), anyString(), eq(42L), anyString(),
                        anyString(), anyString(), anyString(), anyString());
                else verifyNoInteractions(store);
            }
        }
    }

    @Test
    void activeNotificationUsesNewIdempotencyFingerprintAndQueuesOnlyOnce() {
        DiligenceStore store = mock(DiligenceStore.class);
        DiligenceEmailSender sender = mock(DiligenceEmailSender.class);
        DiligenceNotificationService service = new DiligenceNotificationService(store, sender,
                "owner@example.com", "https://radar.example/#/radar", allCompanies());
        String activeFingerprint = ContentHash.sha256("NEW_CONFIRMED_OFFERING|ACTIVE|42");
        String legacyFingerprint = ContentHash.sha256("NEW_CONFIRMED_OFFERING|42");
        when(store.queueNotification(eq("NEW_CONFIRMED_OFFERING"), eq("OFFERING"), eq(42L),
                eq(activeFingerprint), anyString(), anyString(), anyString(), anyString())).thenReturn(true, false);

        assertThat(service.queueNewConfirmed(offering(Status.ACTIVE, MatchStatus.CONFIRMED), packet())).isTrue();
        assertThat(service.queueNewConfirmed(offering(Status.ACTIVE, MatchStatus.CONFIRMED), packet())).isFalse();

        ArgumentCaptor<String> fingerprints = ArgumentCaptor.forClass(String.class);
        verify(store, times(2)).queueNotification(eq("NEW_CONFIRMED_OFFERING"), eq("OFFERING"), eq(42L),
                fingerprints.capture(), anyString(), anyString(), anyString(), anyString());
        assertThat(fingerprints.getAllValues()).containsOnly(activeFingerprint);
        assertThat(activeFingerprint).isNotEqualTo(legacyFingerprint);
    }

    @Test
    void materialChangeRequiresAComparableRawEvidenceBaselineAndRemainsIdempotent() {
        DiligenceStore store = mock(DiligenceStore.class);
        DiligenceEmailSender sender = mock(DiligenceEmailSender.class);
        DiligenceNotificationService service = new DiligenceNotificationService(store, sender,
                "owner@example.com", "https://radar.example/#/radar", allCompanies());
        PlatformCampaign baseline = campaign("PUBLIC_CAMPAIGN_URL", "raw:before", new BigDecimal("100000"));
        PlatformCampaign changed = campaign("PUBLIC_CAMPAIGN_URL", "raw:after", new BigDecimal("200000"));
        String fingerprint = ContentHash.sha256("MATERIAL_OFFERING_CHANGE|42|raw:after");
        when(store.queueNotification(eq("MATERIAL_OFFERING_CHANGE"), eq("OFFERING"), eq(42L),
                eq(fingerprint), anyString(), anyString(), anyString(), anyString())).thenReturn(true, false);

        assertThat(service.queueMaterialChange(null, changed, packet())).isFalse();
        assertThat(service.queueMaterialChange(campaign("PUBLIC_LIVE_DIRECTORY", "raw:directory",
                new BigDecimal("100000")), changed, packet())).isFalse();
        assertThat(service.queueMaterialChange(campaign("PUBLIC_CAMPAIGN_URL", "legacy-parser-fingerprint",
                new BigDecimal("100000")), changed, packet())).isFalse();
        assertThat(service.queueMaterialChange(baseline, changed, packet())).isTrue();
        assertThat(service.queueMaterialChange(baseline, changed, packet())).isFalse();

        verify(store, times(2)).queueNotification(eq("MATERIAL_OFFERING_CHANGE"), eq("OFFERING"), eq(42L),
                eq(fingerprint), anyString(), anyString(), anyString(), anyString());
    }

    @Test void parserUpgradeDoesNotBackfillMaterialChangeNotifications() {
        DiligenceStore store = mock(DiligenceStore.class);
        var sender = mock(DiligenceEmailSender.class);
        var service = new DiligenceNotificationService(store, sender, "owner@example.com", "https://radar.example/#/radar", allCompanies());
        var before = campaign("PUBLIC_CAMPAIGN_URL", "raw:before", new BigDecimal("100000"));
        var parsed = campaign("PUBLIC_CAMPAIGN_URL", "raw:after", new BigDecimal("200000"));
        var current = new PlatformCampaign(parsed.id(), parsed.offeringId(), parsed.platform(), parsed.campaignUrl(),
                parsed.campaignUrlSource(), parsed.campaignUrlConfidence(), parsed.status(), parsed.issuerName(),
                parsed.securityType(), parsed.minimumInvestment(), parsed.pricePerShare(), parsed.valuation(),
                parsed.valuationCap(), parsed.discountPercent(), parsed.targetAmount(), parsed.maximumAmount(),
                parsed.amountRaised(), parsed.investorCount(), parsed.deadline(), parsed.headline(),
                Map.of("_campaignParserVersion", "V1.2D"), parsed.sourceFingerprint(), parsed.lastCheckedAt(), parsed.lastVerifiedAt());
        assertThat(service.queueMaterialChange(before, current, packet())).isFalse();
        verifyNoInteractions(store, sender);
    }

    @Test void failedAccessAndFreshnessMetadataCannotCreateMaterialNotifications() {
        DiligenceStore store = mock(DiligenceStore.class);
        var sender = mock(DiligenceEmailSender.class);
        var service = new DiligenceNotificationService(store, sender, "owner@example.com", "https://radar.example/#/radar", allCompanies());
        var retained = campaign("PUBLIC_CAMPAIGN_URL", "raw:same", new BigDecimal("100000"));
        assertThat(service.queueMaterialChange(retained, retained, packet())).isFalse();
        assertThat(service.queueMaterialChange(retained, null, packet())).isFalse();
        verifyNoInteractions(store, sender);
    }

    @Test void onlyAnOriginalFormCIsDescribedAsNew() {
        assertThat(notice("C", "0001234567-26-000001")).startsWith("Startup Intelligence - New confirmed offering: Acme")
                .contains("newly confirmed").contains("Latest SEC filing: Form C, filed ");
        assertThat(notice("C/A", "0001234567-26-000002"))
                .startsWith("Startup Intelligence - Existing offering, amended: Acme").contains("not a new deal");
        for (String form : new String[] { "C-U", "C-U/A", " c-u " }) {
            assertThat(notice(form, "0001234567-26-000003"))
                    .startsWith("Startup Intelligence - Existing offering, progress update: Acme").contains("not a new deal");
        }
        for (String form : new String[] { null, "", "C-AR" }) {
            assertThat(notice(form, null)).startsWith("Startup Intelligence - Confirmed offering: Acme")
                    .contains("could not tell if it is new").contains("Latest SEC filing: not established");
        }
    }

    @Test void amendmentAfterTheFirstAlertDoesNotSendASecondOne() {
        DiligenceStore store = mock(DiligenceStore.class);
        var service = service(store, allCompanies());
        service.queueNewConfirmed(offering("C", "0001234567-26-000001"), packet());
        service.queueNewConfirmed(offering("C", "0001234567-26-000001"), offering("C/A", "0001234567-26-000002"), packet());
        verify(store, times(2)).queueNotification(anyString(), anyString(), eq(42L),
                eq(ContentHash.sha256("NEW_CONFIRMED_OFFERING|ACTIVE|42")), anyString(), anyString(), anyString(), anyString());
    }

    @Test void companiesOutsideTheChosenIndustriesOrWithoutEnoughInformationSendNoAlerts() {
        for (Outcome outcome : new Outcome[] { Outcome.OTHER_INDUSTRY, Outcome.NOT_ENOUGH_INFORMATION, Outcome.PROMOTIONAL }) {
            DiligenceStore store = mock(DiligenceStore.class);
            var service = service(store, companies(outcome));
            assertThat(service.queueNewConfirmed(offering(Status.ACTIVE, MatchStatus.CONFIRMED), packet())).isFalse();
            assertThat(service.queueReady(packet(PacketStatus.READY))).isFalse();
            assertThat(service.queueMaterialChange(campaign("PUBLIC_CAMPAIGN_URL", "raw:before", new BigDecimal("100000")),
                    campaign("PUBLIC_CAMPAIGN_URL", "raw:after", new BigDecimal("200000")), packet())).isFalse();
            verifyNoInteractions(store);
        }
    }

    @Test void companyInAChosenIndustryStillGetsAReadyAlert() {
        DiligenceStore store = mock(DiligenceStore.class);
        when(store.queueNotification(eq("DILIGENCE_READY"), anyString(), eq(9L), anyString(), anyString(), anyString(),
                anyString(), anyString())).thenReturn(true);
        assertThat(service(store, allCompanies()).queueReady(packet(PacketStatus.READY))).isTrue();
    }

    /** Subject and plain text of the alert for a first-seen offering whose latest filing is this form. */
    private static String notice(String form, String accession) {
        DiligenceStore store = mock(DiligenceStore.class);
        service(store, allCompanies()).queueNewConfirmed(offering(form, accession), packet());
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(store).queueNotification(eq("NEW_CONFIRMED_OFFERING"), eq("OFFERING"), eq(42L), anyString(), anyString(),
                subject.capture(), text.capture(), anyString());
        return subject.getValue() + "\n" + text.getValue();
    }

    private static DiligenceNotificationService service(DiligenceStore store, EmailEligibilityService eligibility) {
        return new DiligenceNotificationService(store, mock(DiligenceEmailSender.class), "owner@example.com",
                "https://radar.example/#/radar", eligibility);
    }

    private static EmailEligibilityService allCompanies() {
        return companies(Outcome.INCLUDED);
    }

    private static EmailEligibilityService companies(Outcome outcome) {
        EmailEligibilityService eligibility = mock(EmailEligibilityService.class);
        when(eligibility.offering(anyLong(), anyLong())).thenReturn(new Decision(outcome, List.of()));
        return eligibility;
    }

    private static Offering offering(Status status, MatchStatus matchStatus) {
        return offering(status, matchStatus, "C", "accession");
    }

    private static Offering offering(String form, String accession) {
        return offering(Status.ACTIVE, MatchStatus.CONFIRMED, form, accession);
    }

    private static Offering offering(Status status, MatchStatus matchStatus, String form, String accession) {
        LocalDateTime now = LocalDateTime.now();
        return new Offering(42, 7L, "Acme", "Acme, Inc.", "0001234567", "Wefunder", "Wefunder Portal LLC",
                "https://wefunder.com/acme", "https://www.sec.gov/example", accession, "020-1", form,
                LocalDate.now(), "REG_CF", "Crowd SAFE", null, null, null, null,
                LocalDate.now().plusDays(30), null, status, "TEST", matchStatus, 100, "Matched", now, now);
    }

    private static Packet packet() {
        return packet(null);
    }

    private static Packet packet(PacketStatus status) {
        return new Packet(9, 7, "Acme", 42, "Wefunder", "https://wefunder.com/acme",
                "https://www.sec.gov/example", status, "CONFIRMED", 75, 90, "Summary", List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), LocalDateTime.now(),
                LocalDateTime.now(), null, "Crowd SAFE", null, null, null, null, null,
                LocalDate.now().plusDays(30), List.of(), List.of(), null, null, "ACTIVE",
                "Verified from official Wefunder campaign", "Established from SEC-filed offering", Map.of());
    }

    private static PlatformCampaign campaign(String source, String fingerprint, BigDecimal target) {
        LocalDateTime now = LocalDateTime.now();
        return new PlatformCampaign(1L, 42L, "WEFUNDER", "https://wefunder.com/acme", source, 95,
                CampaignStatus.ACTIVE, "Acme", "SAFE", new BigDecimal("100"), null, null,
                new BigDecimal("7000000"), null, target, new BigDecimal("1000000"), null, null,
                LocalDate.now().plusDays(30), "Acme", Map.of(), fingerprint, now, now);
    }
}
