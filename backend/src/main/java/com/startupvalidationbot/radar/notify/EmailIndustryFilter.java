package com.startupvalidationbot.radar.notify;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.startupvalidationbot.radar.RadarDomain.Analysis;
import com.startupvalidationbot.radar.RadarDomain.Company;

/**
 * Decides which companies are worth an email. Nothing is hidden in the app.
 *
 * The rules and word lists live in {@code email-industries.properties}. This is separate from
 * {@link com.startupvalidationbot.radar.intel.InterestProfile}, which ranks companies and uses broad
 * words such as "platform" that would let almost any company through.
 */
@Component
public class EmailIndustryFilter {
    private static final Logger log = LoggerFactory.getLogger(EmailIndustryFilter.class);
    private static final String RULES = "/email-industries.properties";
    /** What a company is comes first in its description; passing mentions come later. */
    private static final int LEAD_LENGTH = 220;
    private static final int INCLUDE_SCORE = 2;
    /** A shop or consumer brand that mentions one industry word is still a shop. */
    private static final int INCLUDE_SCORE_OTHER_BUSINESS = 4;
    private static final int MIN_DESCRIPTIVE_WORDS = 4;

    public enum Outcome { INCLUDED, OTHER_INDUSTRY, NOT_ENOUGH_INFORMATION, PROMOTIONAL }

    public record Decision(Outcome outcome, List<String> industries) {
        public boolean included() {
            return outcome == Outcome.INCLUDED;
        }
    }

    private record Industry(String label, List<Pattern> terms, List<Pattern> hints) {
    }

    private final List<Industry> industries;
    private final List<Pattern> ignored;
    private final List<Pattern> boilerplate;
    private final List<Pattern> otherBusiness;
    private final List<Pattern> promotionalPhrases;
    private final List<String> promotionalOpeners;

    @Autowired
    public EmailIndustryFilter(@Value("${email.industries:}") String enabledIndustries) {
        this(loadRules(), enabledIndustries);
    }

    EmailIndustryFilter(Properties rules, String enabledIndustries) {
        this.industries = enabledKeys(rules, enabledIndustries).stream()
                .map(key -> new Industry(rules.getProperty(key + ".label", key),
                        patterns(rules, key + ".terms"), patterns(rules, key + ".hints")))
                .toList();
        this.ignored = patterns(rules, "ignored.phrases");
        this.boilerplate = patterns(rules, "boilerplate.phrases");
        // "Software for restaurants" sells to restaurants; "a restaurant" is one.
        this.otherBusiness = values(rules, "other.terms").stream()
                .map(term -> Pattern.compile("(?<!\\p{Alnum})(?<customer>(?:for|to|helps?|helping|serving|by)"
                        + " (?:\\p{Alnum}+ ){0,3})?" + word(term)))
                .toList();
        this.promotionalPhrases = patterns(rules, "promotional.phrases");
        this.promotionalOpeners = values(rules, "promotional.openers");
    }

    public List<String> industryLabels() {
        return industries.stream().map(Industry::label).toList();
    }

    public Decision classify(Company company, Analysis analysis, String campaignHeadline) {
        // A deterministic analysis only repeats the company record, so it adds no evidence.
        boolean usable = analysis != null && !"DETERMINISTIC".equals(analysis.analysisOrigin());
        List<String> texts = new ArrayList<>(Arrays.asList(company.description(), campaignHeadline));
        if (usable) texts.addAll(Arrays.asList(analysis.sector(), analysis.summary()));
        List<String> categories = new ArrayList<>(company.categories() == null ? List.of() : company.categories());
        categories.add(company.sector());
        return classify(company.name(), categories, texts);
    }

    public Decision classify(String name, List<String> categories, List<String> texts) {
        String cleanName = normalize(name);
        List<String> cleanTexts = texts.stream().map(EmailIndustryFilter::normalize)
                .map(text -> removeAll(text, boilerplate)).filter(text -> !text.isBlank()).toList();
        if (promotional(cleanName, cleanTexts)) return new Decision(Outcome.PROMOTIONAL, List.of());

        String fullLead = cleanName + " . " + cleanTexts.stream().map(EmailIndustryFilter::lead)
                .collect(Collectors.joining(" . "));
        String lead = removeAll(fullLead, ignored);
        String rest = removeAll(cleanTexts.stream().map(text -> text.substring(lead(text).length()))
                .collect(Collectors.joining(" . ")), ignored);
        String category = removeAll(categories.stream().map(EmailIndustryFilter::normalize)
                .collect(Collectors.joining(" . ")), boilerplate);

        int total = 0;
        List<String> matched = new ArrayList<>();
        for (Industry industry : industries) {
            Hits leadTerms = hits(lead, industry.terms());
            Hits leadHints = hits(leadTerms.remaining(), industry.hints());
            Hits restTerms = hits(rest, industry.terms());
            int categoryHit = hits(category, industry.terms()).count() + hits(category, industry.hints()).count() > 0
                    ? 1 : 0;
            int score = 2 * leadTerms.count() + leadHints.count() + restTerms.count() + categoryHit;
            boolean central = leadTerms.count() + leadHints.count() > 0 || restTerms.count() > 1;
            if (central) total += score;
            if (central && score >= INCLUDE_SCORE) matched.add(industry.label());
        }
        boolean otherBusinessNamed = isOtherBusiness(fullLead + " . " + category);
        int required = otherBusinessNamed ? INCLUDE_SCORE_OTHER_BUSINESS : INCLUDE_SCORE;
        if (!matched.isEmpty() && total >= required) return new Decision(Outcome.INCLUDED, List.copyOf(matched));
        return new Decision(!otherBusinessNamed && descriptiveWords(cleanName, cleanTexts) < MIN_DESCRIPTIVE_WORDS
                ? Outcome.NOT_ENOUGH_INFORMATION : Outcome.OTHER_INDUSTRY, List.of());
    }

    private boolean promotional(String name, List<String> texts) {
        // Real names are short; "Got a product that deserves" is the start of a sales pitch.
        if (name.split(" ").length >= 4 && promotionalOpeners.stream().anyMatch(opener -> name.startsWith(opener + " "))) {
            return true;
        }
        String all = String.join(" . ", texts);
        return hits(all, promotionalPhrases).count() >= 2;
    }

    private boolean isOtherBusiness(String text) {
        for (Pattern pattern : otherBusiness) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                if (matcher.group("customer") == null) return true;
            }
        }
        return false;
    }

    private static int descriptiveWords(String name, List<String> texts) {
        Set<String> words = new LinkedHashSet<>();
        texts.forEach(text -> words.addAll(Arrays.asList(text.split("[^\\p{L}\\p{N}]+"))));
        words.removeAll(Arrays.asList(name.split("[^\\p{L}\\p{N}]+")));
        words.removeIf(value -> value.length() < 3);
        return words.size();
    }

    private record Hits(int count, String remaining) {
    }

    /** Counts distinct matches. Matched text is consumed so "ai agent" is not also counted as "ai". */
    private static Hits hits(String text, List<Pattern> patterns) {
        String remaining = text;
        int count = 0;
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(remaining);
            if (!matcher.find()) continue;
            count++;
            remaining = matcher.replaceAll(" | ");
        }
        return new Hits(count, remaining);
    }

    private static String removeAll(String text, List<Pattern> patterns) {
        return hits(text, patterns).remaining().replaceAll("\\s+", " ").trim();
    }

    private static String lead(String text) {
        if (text.length() <= LEAD_LENGTH) return text;
        int end = text.lastIndexOf(' ', LEAD_LENGTH);
        return text.substring(0, end <= 0 ? LEAD_LENGTH : end);
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\-\\u2010-\\u2015_/]+", " ").replaceAll("\\s+", " ").trim();
    }

    private static String word(String term) {
        return "(?<![\\p{L}\\p{N}])" + Pattern.quote(term) + "s?(?![\\p{L}\\p{N}])";
    }

    private static List<Pattern> patterns(Properties rules, String key) {
        return values(rules, key).stream().map(term -> Pattern.compile(word(term))).toList();
    }

    /** Longest first, so the most specific phrase claims its words. */
    private static List<String> values(Properties rules, String key) {
        return list(rules.getProperty(key, "")).stream()
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    private static List<String> list(String commaSeparated) {
        return Arrays.stream(commaSeparated.split(",")).map(EmailIndustryFilter::normalize)
                .filter(value -> !value.isBlank()).distinct().toList();
    }

    private static List<String> enabledKeys(Properties rules, String override) {
        List<String> known = list(rules.getProperty("industries", ""));
        List<String> requested = list(override == null ? "" : override);
        List<String> valid = requested.stream().filter(known::contains).toList();
        if (valid.size() < requested.size()) {
            log.warn("email_industries_unknown requested={} known={}", requested, known);
        }
        return valid.isEmpty() ? known : valid;
    }

    static Properties loadRules() {
        Properties rules = new Properties();
        try (Reader reader = new InputStreamReader(EmailIndustryFilter.class.getResourceAsStream(RULES),
                StandardCharsets.UTF_8)) {
            rules.load(reader);
            return rules;
        } catch (IOException error) {
            throw new IllegalStateException("Could not read " + RULES, error);
        }
    }
}
