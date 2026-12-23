package com.startupvalidationbot.diligence.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.startupvalidationbot.diligence.DiligenceDomain.Packet;
import com.startupvalidationbot.diligence.DiligenceDomain.PlatformCampaign;
import com.startupvalidationbot.diligence.DiligenceStore;
import com.startupvalidationbot.offering.OfferingDomain.MatchStatus;
import com.startupvalidationbot.offering.OfferingDomain.Offering;
import com.startupvalidationbot.offering.OfferingDomain.Status;
import com.startupvalidationbot.radar.ContentHash;
import com.startupvalidationbot.radar.notify.EmailEligibilityService;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter.Decision;
import com.startupvalidationbot.radar.source.PlainText;

@Service
public class DiligenceNotificationService {
    private static final Logger log = LoggerFactory.getLogger(DiligenceNotificationService.class);
    private final DiligenceStore store;
    private final DiligenceEmailSender sender;
    private final String recipient;
    private final String appUrl;
    private final EmailEligibilityService eligibility;

    public DiligenceNotificationService(DiligenceStore store, DiligenceEmailSender sender,
            @Value("${startup.intelligence.email-recipient:${deal.scout.email-recipient:}}") String recipient,
            @Value("${radar.app-url:http://127.0.0.1:5173/#/radar}") String appUrl,
            EmailEligibilityService eligibility) {
        this.store = store; this.sender = sender; this.recipient = recipient == null ? "" : recipient.trim();
        this.appUrl = appUrl;
        this.eligibility = eligibility;
    }

    public boolean queueReady(Packet packet) {
        if (recipient.isBlank()
                || packet.status() != com.startupvalidationbot.diligence.DiligenceDomain.PacketStatus.READY
                || !belongsInEmail(packet)) return false;
        String fingerprint = ContentHash.sha256("DILIGENCE_READY|" + packet.offeringId());
        String subject = "Startup Intelligence - Diligence ready: " + name(packet);
        String disclaimer = "Research only. Not an investment recommendation.";
        String text = name(packet) + " has a public-evidence diligence packet ready for review.\n\n"
                + "Platform: " + packet.platform() + "\nSecurity: " + value(packet.securityType())
                + "\nMinimum: " + value(packet.minimumInvestment()) + "\nDiligence: READY\n\n"
                + "Review: " + appUrl.replace("#/radar", "#/review/" + packet.id()) + "\n\n" + disclaimer;
        String html = "<h1>Diligence ready: " + escape(name(packet)) + "</h1><p>Platform: "
                + escape(packet.platform()) + "</p><p>Security: " + escape(value(packet.securityType()))
                + "</p><p><a href=\"" + escape(appUrl.replace("#/radar", "#/review/" + packet.id()))
                + "\">Review diligence</a></p><p>" + disclaimer + "</p>";
        return store.queueNotification("DILIGENCE_READY", "DILIGENCE_PACKET", packet.id(), fingerprint,
                recipient, subject, text, html);
    }

    public boolean queueNewConfirmed(Offering offering, Packet packet) {
        return queueNewConfirmed(null, offering, packet);
    }

    public boolean queueNewConfirmed(Offering previous, Offering offering, Packet packet) {
        if (recipient.isBlank() || offering.matchStatus() != MatchStatus.CONFIRMED
                || offering.status() != Status.ACTIVE) return false;
        if (previous != null && previous.matchStatus() == MatchStatus.CONFIRMED
                && java.util.Objects.equals(previous.accessionNumber(), offering.accessionNumber())) return false;
        if (!belongsInEmail(packet)) return false;
        String fingerprint = ContentHash.sha256("NEW_CONFIRMED_OFFERING|ACTIVE|" + offering.id());
        FilingNotice notice = FilingNotice.of(offering.filingType());
        String filing = "Latest SEC filing: " + (notice.known() ? "Form " + offering.filingType().trim() : "not established")
                + (offering.filingDate() == null ? "" : ", filed " + offering.filingDate());
        String subject = "Startup Intelligence - " + notice.heading() + ": " + name(packet);
        String text = name(packet) + " " + notice.sentence() + "\n\n" + filing
                + "\nPlatform: " + value(packet.platform()) + "\nSecurity: " + value(packet.securityType())
                + "\nReview: " + reviewUrl(packet.id()) + "\n\nResearch only. Not an investment recommendation.";
        String html = "<h1>" + notice.heading() + ": " + escape(name(packet)) + "</h1><p>"
                + escape(name(packet)) + " " + notice.sentence() + "</p><p>" + escape(filing)
                + "</p><p>Platform: " + escape(value(packet.platform())) + "</p><p>Security: "
                + escape(value(packet.securityType()))
                + "</p><p><a href=\"" + escape(reviewUrl(packet.id())) + "\">Review public evidence</a></p>"
                + "<p>Research only. Not an investment recommendation.</p>";
        return store.queueNotification("NEW_CONFIRMED_OFFERING", "OFFERING", offering.id(), fingerprint,
                recipient, subject, text, html);
    }

    public boolean queueMaterialChange(PlatformCampaign previous, PlatformCampaign current, Packet packet) {
        if (recipient.isBlank() || !comparableBaseline(previous, current)
                || !materiallyChanged(previous, current)
                || !belongsInEmail(packet)) return false;
        String fingerprint = ContentHash.sha256("MATERIAL_OFFERING_CHANGE|" + current.offeringId() + "|"
                + current.sourceFingerprint());
        String subject = "Startup Intelligence - Offering changed: " + name(packet);
        String text = name(packet) + " has a material public offering change.\n\n"
                + changeSummary(previous, current) + "\nReview: " + reviewUrl(packet.id())
                + "\n\nResearch only. Not an investment recommendation.";
        String html = "<h1>Offering changed: " + escape(name(packet)) + "</h1><p>"
                + escape(changeSummary(previous, current)) + "</p><p><a href=\"" + escape(reviewUrl(packet.id()))
                + "\">Review diligence</a></p><p>Research only. Not an investment recommendation.</p>";
        return store.queueNotification("MATERIAL_OFFERING_CHANGE", "OFFERING", current.offeringId(), fingerprint,
                recipient, subject, text, html);
    }

    public SendCounts sendPending() {
        int sent = 0; int failed = 0;
        if (!configured()) return new SendCounts(0, 0);
        for (DiligenceStore.NotificationEvent event : store.pendingNotifications(10)) {
            DiligenceEmailSender.SendResult result = sender.send(event.recipient(), event.subject(), event.text(), event.html());
            if (result.ok()) { store.notificationSent(event.id(), result.messageId()); sent++; }
            else { store.notificationFailed(event.id(), result.error()); failed++; }
        }
        return new SendCounts(sent, failed);
    }

    public boolean configured() { return sender.configured() && !recipient.isBlank(); }

    private boolean belongsInEmail(Packet packet) {
        Decision decision = eligibility.offering(packet.radarCompanyId(), packet.offeringId());
        if (!decision.included()) {
            log.info("company_email_held companyId={} offeringId={} reason={}", packet.radarCompanyId(),
                    packet.offeringId(), decision.outcome());
        }
        return decision.included();
    }

    /** Only an original Form C is a new deal. Amendments and updates belong to an existing one. */
    private enum FilingNotice {
        NEW("New confirmed offering", "has a newly confirmed public Regulation Crowdfunding offering."),
        AMENDMENT("Existing offering, amended",
                "amended an offering it had already filed. This is not a new deal, but it is new to your tracker."),
        UPDATE("Existing offering, progress update",
                "filed a progress update on an existing offering. This is not a new deal, but it is new to your tracker."),
        UNKNOWN("Confirmed offering",
                "has a confirmed public Regulation Crowdfunding offering. We could not tell if it is new.");

        private final String heading;
        private final String sentence;

        FilingNotice(String heading, String sentence) { this.heading = heading; this.sentence = sentence; }
        String heading() { return heading; }
        String sentence() { return sentence; }
        boolean known() { return this != UNKNOWN; }

        static FilingNotice of(String form) {
            return switch (form == null ? "" : form.trim().toUpperCase(java.util.Locale.ROOT)) {
                case "C" -> NEW;
                case "C/A" -> AMENDMENT;
                case "C-U", "C-U/A" -> UPDATE;
                default -> UNKNOWN;
            };
        }
    }

    private static String name(Packet packet) { return PlainText.withoutLinks(packet.companyName()); }
    private String reviewUrl(long packetId) { return appUrl.replace("#/radar", "#/review/" + packetId); }
    private static boolean comparableBaseline(PlatformCampaign previous, PlatformCampaign current) {
        return previous != null && current != null
                && java.util.Objects.equals(previous.platform(), current.platform())
                && java.util.Objects.equals(previous.campaignUrl(), current.campaignUrl())
                && java.util.Objects.equals(previous.campaignUrlSource(), current.campaignUrlSource())
                && java.util.Objects.equals(previous.facts().get("_campaignParserVersion"), current.facts().get("_campaignParserVersion"))
                && rawFingerprint(previous.sourceFingerprint()) && rawFingerprint(current.sourceFingerprint())
                && !java.util.Objects.equals(previous.sourceFingerprint(), current.sourceFingerprint());
    }
    private static boolean rawFingerprint(String value) { return value != null && value.startsWith("raw:"); }
    private static boolean materiallyChanged(PlatformCampaign left, PlatformCampaign right) {
        return !java.util.Objects.equals(left.status(), right.status())
                || !java.util.Objects.equals(left.securityType(), right.securityType())
                || !sameMoney(left.valuation(), right.valuation())
                || !sameMoney(left.valuationCap(), right.valuationCap())
                || !sameMoney(left.targetAmount(), right.targetAmount())
                || !sameMoney(left.maximumAmount(), right.maximumAmount())
                || !java.util.Objects.equals(left.deadline(), right.deadline());
    }
    private static boolean sameMoney(java.math.BigDecimal left, java.math.BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }
    private static String changeSummary(PlatformCampaign left, PlatformCampaign right) {
        java.util.List<String> values = new java.util.ArrayList<>();
        if (!java.util.Objects.equals(left.status(), right.status())) values.add("Status: " + left.status() + " -> " + right.status());
        if (!java.util.Objects.equals(left.securityType(), right.securityType())) values.add("Security terms changed");
        if (!sameMoney(left.valuation(), right.valuation()) || !sameMoney(left.valuationCap(), right.valuationCap())) values.add("Valuation or cap changed");
        if (!sameMoney(left.targetAmount(), right.targetAmount()) || !sameMoney(left.maximumAmount(), right.maximumAmount())) values.add("Target or maximum changed");
        if (!java.util.Objects.equals(left.deadline(), right.deadline())) values.add("Deadline changed");
        return String.join("; ", values) + ".";
    }
    private static String value(Object value) { return value == null ? "Could not establish" : value.toString(); }
    private static String escape(String value) { return value == null ? "" : value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;"); }
    public record SendCounts(int sent, int failed) { }
}
