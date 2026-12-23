package com.startupvalidationbot.diligence.discovery;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import org.springframework.web.util.HtmlUtils;

import com.startupvalidationbot.radar.notify.VagueText;
import com.startupvalidationbot.radar.source.HtmlScanner;
import com.startupvalidationbot.radar.source.PlainText;

/**
 * What a company says it does, in its own words, from a page the bot has already fetched.
 *
 * SEC crowdfunding filings carry no business description in their readable form; it is only in PDF
 * exhibits. The issuer's homepage and campaign page usually say it in their title, description or heading.
 * Pages are untrusted, so patterns here only ever see short, already cut text.
 */
public final class PageDescription {
    private static final int MAX_LENGTH = 400;
    private static final int MAX_PART_LENGTH = 1000;
    private static final Pattern NOT_A_COMPANY_PAGE = Pattern.compile("(?i)\\b(domain (?:name )?(?:is |may be )?for sale"
            + "|buy this domain|parked (?:free|domain)|coming soon|under construction|just a moment|page not found"
            + "|access denied|default web page)\\b");
    /** Text the funding platform adds to every campaign. It describes the platform, not the company. */
    private static final Pattern PLATFORM_CALL_TO_ACTION = Pattern.compile("(?i)^\\s*(?:invest|reserve) in\\s+"
            + "|\\s*[-\\u2013\\u2014]?\\s*is (?:now )?accepting investments on republic\\b.*$"
            + "|\\binvest and follow updates from the team\\b\\.?");
    private static final Pattern PLATFORM_NAME = Pattern.compile("(?i)\\b(wefunder|republic|startengine|netcapital)\\b");
    private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=[.!?])\\s+|\\s+[|\\u00b7\\u2190\\u2013\\u2014]\\s+");

    private PageDescription() { }

    /** Returns null when the page has nothing usable. */
    public static String from(String html) {
        Parts page = new Parts();
        HtmlScanner.scan(html, page);
        List<String> parts = new ArrayList<>();
        for (String raw : Arrays.asList(page.description == null ? page.socialDescription : page.description,
                page.title, page.heading)) {
            String text = clean(raw);
            if (NOT_A_COMPANY_PAGE.matcher(text).find()) return null;
            if (!text.isBlank() && parts.stream().noneMatch(part -> contains(part, text))) parts.add(text);
        }
        return parts.isEmpty() ? null : bounded(String.join(" ", parts));
    }

    /** Joins page texts, or returns null when they do not say what the company does. */
    public static String combine(String companyName, String... texts) {
        List<String> present = Arrays.stream(texts).filter(Objects::nonNull).distinct().toList();
        return VagueText.isVague(companyName, present) ? null : bounded(String.join(" ", present));
    }

    /** Keeps the first title, h1 and description tags, ignoring titles inside drawings. */
    private static final class Parts implements HtmlScanner.Visitor {
        private String title;
        private String heading;
        private String description;
        private String socialDescription;
        private String ignoring;
        private String reading;
        private final StringBuilder text = new StringBuilder();

        @Override
        public void open(String name, Map<String, String> attributes) {
            if (ignoring != null) return;
            if (name.equals("svg") || name.equals("noscript")) {
                ignoring = name;
            } else if (name.equals("title") && title == null || name.equals("h1") && heading == null) {
                reading = name;
                text.setLength(0);
            } else if (name.equals("meta")) {
                String content = attributes.getOrDefault("content", "");
                if (content.isBlank()) return;
                String key = attributes.getOrDefault("name", attributes.getOrDefault("property", ""))
                        .toLowerCase(Locale.ROOT);
                if (key.equals("description") && description == null) description = content;
                if (socialDescription == null && key.matches("(og|twitter):description")) socialDescription = content;
            }
        }

        @Override
        public void close(String name) {
            if (name.equals(ignoring)) {
                ignoring = null;
            } else if (ignoring == null && name.equals(reading)) {
                if (!text.toString().isBlank()) {
                    if (name.equals("title")) title = text.toString();
                    else heading = text.toString();
                }
                reading = null;
            }
        }

        @Override
        public void text(String value) {
            if (reading == null || ignoring != null || text.length() >= MAX_PART_LENGTH) return;
            text.append(value, 0, Math.min(value.length(), MAX_PART_LENGTH)).append(' ');
        }
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        String text = HtmlUtils.htmlUnescape(raw.substring(0, Math.min(raw.length(), MAX_PART_LENGTH)));
        // Unescaping can produce new markup, and this text is later shown in email.
        text = PlainText.withoutLinks(text.replaceAll("[<>]", " "));
        text = PLATFORM_CALL_TO_ACTION.matcher(text).replaceAll("");
        List<String> sentences = Arrays.stream(SENTENCE_BREAK.split(text)).map(String::trim)
                .filter(sentence -> !sentence.isEmpty() && !PLATFORM_NAME.matcher(sentence).find())
                .map(sentence -> sentence.matches(".*[.!?\\u2026]") ? sentence : sentence + ".").toList();
        return String.join(" ", sentences);
    }

    private static boolean contains(String longer, String shorter) {
        return longer.toLowerCase(Locale.ROOT).contains(shorter.toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", ""));
    }

    private static String bounded(String text) {
        if (text.length() <= MAX_LENGTH) return text;
        int end = text.lastIndexOf(' ', MAX_LENGTH);
        return text.substring(0, end <= 0 ? MAX_LENGTH : end);
    }
}
