package com.startupvalidationbot.diligence.discovery;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.web.util.HtmlUtils;

/**
 * What a company says it does, in its own words, from a page the bot has already fetched.
 *
 * SEC crowdfunding filings carry no business description in their readable form; it is only in PDF
 * exhibits. The issuer's homepage and campaign page usually say it in their title, description or heading.
 */
public final class PageDescription {
    private static final int MAX_LENGTH = 400;
    private static final int MIN_WORDS_BESIDES_NAME = 3;
    private static final Pattern NOT_CONTENT = Pattern.compile(
            "(?is)<!--.*?-->|<(script|style|svg|noscript)\\b[^>]*>.*?</\\1>");
    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>(.*?)</title>");
    private static final Pattern H1 = Pattern.compile("(?is)<h1[^>]*>(.*?)</h1>");
    private static final Pattern META = Pattern.compile("(?is)<meta\\b(?:[^>\"']|\"[^\"]*\"|'[^']*')*>");
    private static final Pattern ATTRIBUTE = Pattern.compile("(?is)([a-z:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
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
        String page = NOT_CONTENT.matcher(html == null ? "" : html).replaceAll(" ");
        List<String> parts = new ArrayList<>();
        for (String raw : Arrays.asList(metaDescription(page), first(page, TITLE), first(page, H1))) {
            String text = clean(raw);
            if (NOT_A_COMPANY_PAGE.matcher(text).find()) return null;
            if (!text.isBlank() && parts.stream().noneMatch(part -> contains(part, text))) parts.add(text);
        }
        return parts.isEmpty() ? null : bounded(String.join(" ", parts));
    }

    /** Joins page texts, or returns null when they say little more than the company's name. */
    public static String combine(String companyName, String... texts) {
        String joined = String.join(" ", Arrays.stream(texts).filter(Objects::nonNull).distinct().toList());
        Set<String> words = words(joined);
        words.removeAll(words(companyName));
        return words.size() < MIN_WORDS_BESIDES_NAME ? null : bounded(joined);
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        String text = HtmlUtils.htmlUnescape(raw.replaceAll("(?s)<[^>]+>", " "));
        // Unescaping can produce new markup, and this text is later shown in email.
        text = text.replaceAll("[<>\\p{Cntrl}\\u00a0]+", " ").replaceAll("\\s+", " ").trim();
        text = PLATFORM_CALL_TO_ACTION.matcher(text).replaceAll("");
        List<String> sentences = Arrays.stream(SENTENCE_BREAK.split(text)).map(String::trim)
                .filter(sentence -> !sentence.isEmpty() && !PLATFORM_NAME.matcher(sentence).find())
                .map(sentence -> sentence.matches(".*[.!?\\u2026]") ? sentence : sentence + ".").toList();
        return String.join(" ", sentences);
    }

    private static String metaDescription(String page) {
        String social = null;
        Matcher tags = META.matcher(page);
        while (tags.find()) {
            String name = null;
            String content = null;
            Matcher attributes = ATTRIBUTE.matcher(tags.group());
            while (attributes.find()) {
                String value = attributes.group(2) == null ? attributes.group(3) : attributes.group(2);
                String key = attributes.group(1).toLowerCase(Locale.ROOT);
                if (key.equals("name") || key.equals("property")) name = value.toLowerCase(Locale.ROOT);
                if (key.equals("content")) content = value;
            }
            if (name == null || content == null || content.isBlank()) continue;
            if (name.equals("description")) return content;
            if (social == null && name.matches("(og|twitter):description")) social = content;
        }
        return social;
    }

    private static boolean contains(String longer, String shorter) {
        return longer.toLowerCase(Locale.ROOT).contains(shorter.toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", ""));
    }

    private static Set<String> words(String text) {
        Set<String> words = new LinkedHashSet<>(Arrays.asList(
                (text == null ? "" : text).toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")));
        words.removeIf(word -> word.length() < 3);
        return words;
    }

    private static String bounded(String text) {
        if (text.length() <= MAX_LENGTH) return text;
        int end = text.lastIndexOf(' ', MAX_LENGTH);
        return text.substring(0, end <= 0 ? MAX_LENGTH : end);
    }

    private static String first(String html, Pattern pattern) {
        Matcher matcher = pattern.matcher(html);
        return matcher.find() ? matcher.group(1) : null;
    }
}
