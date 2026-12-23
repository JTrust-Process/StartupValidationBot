package com.startupvalidationbot.radar.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.startupvalidationbot.radar.RadarDomain.Company;
import com.startupvalidationbot.radar.RadarStore;
import com.startupvalidationbot.diligence.DiligenceDomain.Packet;
import com.startupvalidationbot.diligence.DiligenceStore;
import com.startupvalidationbot.diligence.notification.DiligenceEmailSender;
import com.startupvalidationbot.radar.notify.EmailEligibilityService;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter.Decision;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter.Outcome;
import com.startupvalidationbot.radar.source.PlainText;

@Service
public class RadarDigestService {
    private static final Logger log = LoggerFactory.getLogger(RadarDigestService.class);
    private static final int SECTION_LIMIT = 5;
    private static final int SUMMARY_LENGTH = 220;
    private static final int LEFT_OUT_NAMES = 10;
    private static final int NAME_LENGTH = 80;
    private static final String DISCLAIMER = "This is a research shortlist, not financial advice. "
            + "Review primary sources, offering documents, and risks before making decisions.";

    private final RadarStore store;
    private final ObjectMapper objectMapper;
    private final String appUrl;
    private final String dealScoutRunUrl;
    private final String dealScoutToken;
    private final String emailSendUrl;
    private final String emailToken;
    private final DiligenceStore diligenceStore;
    private final DiligenceEmailSender directEmailSender;
    private final String intelligenceRecipient;
    private final EmailEligibilityService eligibility;
    private final EmailIndustryFilter industryFilter;
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public RadarDigestService(RadarStore store, ObjectMapper objectMapper,
            @Value("${radar.app-url:http://localhost:5173/#/radar}") String appUrl,
            @Value("${radar.deal-scout-run-url:}") String dealScoutRunUrl,
            @Value("${radar.deal-scout-token:}") String dealScoutToken,
            @Value("${radar.email-send-url:}") String emailSendUrl,
            @Value("${radar.email-token:}") String emailToken,
            DiligenceStore diligenceStore, DiligenceEmailSender directEmailSender,
            @Value("${startup.intelligence.email-recipient:${deal.scout.email-recipient:}}") String intelligenceRecipient,
            EmailEligibilityService eligibility, EmailIndustryFilter industryFilter) {
        this.store = store;
        this.objectMapper = objectMapper;
        this.appUrl = appUrl;
        this.dealScoutRunUrl = dealScoutRunUrl;
        this.dealScoutToken = dealScoutToken;
        this.emailSendUrl = emailSendUrl;
        this.emailToken = emailToken;
        this.diligenceStore = diligenceStore;
        this.directEmailSender = directEmailSender;
        this.intelligenceRecipient = intelligenceRecipient == null ? "" : intelligenceRecipient.trim();
        this.eligibility = eligibility;
        this.industryFilter = industryFilter;
    }

    public DigestResult generateAndMaybeSend(boolean send) {
        Digest content = collect(LocalDateTime.now().minusDays(7));
        String subject = content.isEmpty() ? "Weekly Startup Intelligence - nothing matched this week"
                : "Weekly Startup Intelligence - companies and deals to review";
        String text = buildText(content);
        String html = buildHtml(content);
        String periodKey = weeklyPeriodKey();

        if (!send) {
            store.saveDigest(periodKey, subject, text, html, "PREVIEW", null,
                    null);
            return new DigestResult(true, false, periodKey, subject, text, html, null, null);
        }
        if (directEmailSender.configured() && !intelligenceRecipient.isBlank()) {
            DiligenceEmailSender.SendResult result = directEmailSender.send(intelligenceRecipient, subject, text, html);
            store.saveDigest(periodKey, subject, text, html, result.ok() ? "SENT" : "FAILED", result.messageId(), result.error());
            return new DigestResult(result.ok(), result.ok(), periodKey, subject, text, html,
                    result.messageId(), result.error());
        }
        if (emailSendUrl.isBlank()) {
            String error = "Resend and legacy email endpoint are not configured.";
            store.saveDigest(periodKey, subject, text, html, "PREVIEW", null, error);
            return new DigestResult(true, false, periodKey, subject, text, html, null, error);
        }

        try {
            Map<String, Object> payload = Map.of("subject", subject, "text", text, "html", html);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(emailSendUrl))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)));
            if (!emailToken.isBlank()) {
                builder.header("Authorization", "Bearer " + emailToken);
            }
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode result = objectMapper.readTree(response.body());
            if (response.statusCode() < 200 || response.statusCode() >= 300 || !result.path("ok").asBoolean(false)) {
                String error = result.path("error").asText("email endpoint returned HTTP " + response.statusCode());
                store.saveDigest(periodKey, subject, text, html, "FAILED", null, error);
                return new DigestResult(false, false, periodKey, subject, text, html, null, error);
            }
            String messageId = result.path("id").asText(null);
            store.saveDigest(periodKey, subject, text, html, "SENT", messageId, null);
            return new DigestResult(true, true, periodKey, subject, text, html, messageId, null);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            String message = "Digest email request was interrupted";
            store.saveDigest(periodKey, subject, text, html, "FAILED", null, message);
            return new DigestResult(false, false, periodKey, subject, text, html, null, message);
        } catch (Exception error) {
            store.saveDigest(periodKey, subject, text, html, "FAILED", null, error.getMessage());
            return new DigestResult(false, false, periodKey, subject, text, html, null, error.getMessage());
        }
    }

    /** Only what is new or refreshed since the last weekly email, in the chosen industries. */
    private Digest collect(LocalDateTime since) {
        // Every candidate is classified before a list is cut to size, so these counts are complete.
        LeftOut leftOut = new LeftOut(new HashSet<>(), new HashSet<>(), new LinkedHashMap<>());
        List<Item> companies = store.listCompanies().stream()
                .filter(company -> !company.ignored() && isSince(company.firstSeenAt(), since))
                .sorted(Comparator.comparingInt(Company::radarScore).thenComparingInt(Company::personalScore)
                        .thenComparing(Company::firstSeenAt).reversed())
                .filter(company -> included(eligibility.company(company), company.id(), company.name(), leftOut))
                .toList().stream().limit(SECTION_LIMIT)
                .map(company -> new Item(PlainText.withoutLinks(company.name()), shorten(company.description()),
                        appUrl + "/company/" + company.id()))
                .toList();
        // The user picked these companies by hand, so the industry filter does not apply.
        List<Item> watched = store.listWatchedCompanies().stream()
                .filter(company -> isSince(company.lastSeenAt(), since))
                .sorted(Comparator.comparing(Company::lastSeenAt).reversed()).limit(SECTION_LIMIT)
                .map(company -> new Item(PlainText.withoutLinks(company.name()), "Seen again on " + company.lastSeenAt().toLocalDate() + ".",
                        appUrl + "/company/" + company.id()))
                .toList();
        List<Item> deals = fetchDealScoutCandidates().stream()
                .filter(candidate -> industryFilter.classify(candidate.companyName(), List.of(),
                        List.of(candidate.sector())).included())
                .limit(SECTION_LIMIT)
                .map(candidate -> new Item(PlainText.withoutLinks(candidate.companyName()), "Review priority " + candidate.score() + ". "
                        + (candidate.whyMatched().isEmpty() ? "Review source and eligibility."
                                : PlainText.withoutLinks(candidate.whyMatched().get(0))), candidate.sourceUrl()))
                .toList();
        Set<Long> listed = new HashSet<>();
        List<Item> diligence = diligenceStore.list(null).stream()
                .filter(packet -> isSince(packet.lastRefreshedAt(), since))
                .filter(packet -> List.of("READY", "PARTIAL", "NEEDS_REVIEW").contains(packet.status().name()))
                .filter(packet -> included(eligibility.offering(packet.radarCompanyId(), packet.offeringId()),
                        packet.radarCompanyId(), packet.companyName(), leftOut))
                .filter(packet -> listed.add(packet.radarCompanyId()))
                .toList().stream().limit(SECTION_LIMIT)
                .map(packet -> new Item(PlainText.withoutLinks(packet.companyName()), statusLabel(packet) + ", " + packet.completeness()
                        + "% complete.", appUrl.replace("#/radar", "#/review/" + packet.id())))
                .toList();
        List<Section> sections = List.of(new Section("New companies to research", companies),
                new Section("Your watchlist this week", watched),
                new Section("Private-market deals to review", deals),
                new Section("Diligence updates", diligence)).stream()
                .filter(section -> !section.items().isEmpty()).toList();
        leftOut.otherIndustry().keySet().removeAll(leftOut.included());
        return new Digest(sections, leftOut.unsorted().size(), leftOut.otherIndustry().size(),
                leftOut.otherIndustry().values().stream().map(RadarDigestService::plainName)
                        .filter(name -> !name.isBlank()).limit(LEFT_OUT_NAMES).toList());
    }

    private static boolean included(Decision decision, long companyId, String name, LeftOut leftOut) {
        if (decision.included()) leftOut.included().add(companyId);
        if (decision.outcome() == Outcome.NOT_ENOUGH_INFORMATION) leftOut.unsorted().add(companyId);
        if (decision.outcome() == Outcome.OTHER_INDUSTRY) leftOut.otherIndustry().putIfAbsent(companyId, name);
        return decision.included();
    }

    private static String plainName(String name) {
        String value = PlainText.withoutLinks(name);
        return value.length() <= NAME_LENGTH ? value : value.substring(0, NAME_LENGTH) + "...";
    }

    private static boolean isSince(LocalDateTime value, LocalDateTime since) {
        return value != null && !value.isBefore(since);
    }

    private static String statusLabel(Packet packet) {
        return switch (packet.status()) {
            case READY -> "Ready to review";
            case PARTIAL -> "Some facts missing";
            default -> "Needs review";
        };
    }

    private static String shorten(String description) {
        String value = value(PlainText.withoutLinks(description), "No source summary yet.");
        if (value.length() <= SUMMARY_LENGTH) return value;
        int end = value.lastIndexOf(' ', SUMMARY_LENGTH);
        return value.substring(0, end <= 0 ? SUMMARY_LENGTH : end) + "...";
    }

    /** Deal Scout is optional. When it is off or failing, the email leaves it out and the log says why. */
    private List<DealCandidate> fetchDealScoutCandidates() {
        if (dealScoutRunUrl.isBlank()) return List.of();
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(dealScoutRunUrl))
                    .timeout(Duration.ofSeconds(90))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"send\":false}"));
            if (!dealScoutToken.isBlank()) {
                builder.header("Authorization", "Bearer " + dealScoutToken);
            }
            HttpResponse<String> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                log.warn("digest_deal_scout_unavailable httpStatus={}", response.statusCode());
                return List.of();
            }
            List<DealCandidate> candidates = new ArrayList<>();
            for (JsonNode node : objectMapper.readTree(response.body()).path("candidates")) {
                candidates.add(new DealCandidate(node.path("companyName").asText("Unknown company"),
                        node.path("sector").asText("Unknown"), node.path("score").asInt(0),
                        strings(node.path("whyMatched")), node.path("sourceUrl").asText("")));
            }
            return List.copyOf(candidates);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            log.warn("digest_deal_scout_unavailable error=interrupted");
        } catch (Exception error) {
            log.warn("digest_deal_scout_unavailable error={}", error.getClass().getSimpleName());
        }
        return List.of();
    }

    private String buildText(Digest digest) {
        StringBuilder body = new StringBuilder("STARTUP INTELLIGENCE WEEKLY\n\n");
        if (digest.isEmpty()) body.append(nothingMatched()).append("\n\n");
        for (Section section : digest.sections()) {
            body.append(section.title().toUpperCase(Locale.ROOT)).append("\n\n");
            for (Item item : section.items()) {
                body.append(item.name()).append("\n").append(item.detail()).append("\n");
                if (!item.url().isBlank()) body.append(item.url()).append("\n");
                body.append("\n");
            }
        }
        if (digest.otherIndustry() > 0) body.append(otherIndustryNote(digest)).append("\n\n");
        if (digest.unsorted() > 0) body.append(unsortedNote(digest)).append("\n").append(appUrl).append("\n\n");
        return body.append(DISCLAIMER).append("\n").toString();
    }

    private String buildHtml(Digest digest) {
        StringBuilder body = new StringBuilder("<!doctype html><html><body style=\"font-family:Arial,sans-serif;"
                + "color:#172033;line-height:1.5;max-width:640px\">"
                + "<h1 style=\"font-size:22px\">Startup Intelligence Weekly</h1>");
        if (digest.isEmpty()) body.append("<p>").append(escape(nothingMatched())).append("</p>");
        for (Section section : digest.sections()) {
            body.append("<h2 style=\"font-size:17px;margin:24px 0 8px\">").append(escape(section.title())).append("</h2>");
            for (Item item : section.items()) {
                String name = escape(item.name());
                body.append("<p style=\"margin:0 0 14px\"><strong>")
                        .append(webLink(item.url()) ? "<a href=\"" + escape(item.url()) + "\">" + name + "</a>" : name)
                        .append("</strong><br>").append(escape(item.detail())).append("</p>");
            }
        }
        if (digest.otherIndustry() > 0) body.append("<p>").append(escape(otherIndustryNote(digest))).append("</p>");
        if (digest.unsorted() > 0) {
            body.append("<p>").append(escape(unsortedNote(digest))).append(" <a href=\"").append(escape(appUrl))
                    .append("\">Open the app</a></p>");
        }
        return body.append("<p style=\"font-size:12px;color:#5b6475\">").append(escape(DISCLAIMER))
                .append("</p></body></html>").toString();
    }

    private String nothingMatched() {
        return "Nothing new matched your industries this week ("
                + String.join(", ", industryFilter.industryLabels()) + ").";
    }

    /** Names the companies the filter held back, so that a wrong call can be noticed. */
    private static String otherIndustryNote(Digest digest) {
        String count = digest.otherIndustry() == 1 ? "1 company was left out as another industry"
                : digest.otherIndustry() + " companies were left out as other industries";
        if (digest.otherNames().isEmpty()) return count + ".";
        int more = digest.otherIndustry() - digest.otherNames().size();
        return count + ": " + String.join("; ", digest.otherNames()) + (more > 0 ? "; and " + more + " more." : ".");
    }

    private static String unsortedNote(Digest digest) {
        return digest.unsorted() == 1
                ? "1 company had too little information to sort by industry, so it is only in the app."
                : digest.unsorted() + " companies had too little information to sort by industry, so they are only in the app.";
    }

    /** Deal Scout source links come from outside the app. */
    private static boolean webLink(String url) {
        return url.startsWith("https://") || url.startsWith("http://");
    }

    private static String weeklyPeriodKey() {
        LocalDate now = LocalDate.now();
        WeekFields fields = WeekFields.ISO;
        return now.get(fields.weekBasedYear()) + "-W" + String.format("%02d", now.get(fields.weekOfWeekBasedYear()));
    }

    private static List<String> strings(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(value -> values.add(value.asText()));
        }
        return values;
    }

    private static String value(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private record DealCandidate(String companyName, String sector, int score, List<String> whyMatched,
            String sourceUrl) {
    }

    private record Item(String name, String detail, String url) {
    }

    private record Section(String title, List<Item> items) {
    }

    /** Companies each list turned away, by id, because a company can be in more than one list. */
    private record LeftOut(Set<Long> included, Set<Long> unsorted, Map<Long, String> otherIndustry) {
    }

    private record Digest(List<Section> sections, int unsorted, int otherIndustry, List<String> otherNames) {
        boolean isEmpty() {
            return sections.isEmpty();
        }
    }

    public record DigestResult(boolean ok, boolean sent, String periodKey, String subject, String text, String html,
            String messageId, String error) {
    }
}
