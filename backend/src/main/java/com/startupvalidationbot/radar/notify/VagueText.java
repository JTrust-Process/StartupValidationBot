package com.startupvalidationbot.radar.notify;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Tells "Innovative solutions for a changing world" from text that says what a company does. */
public final class VagueText {
    private static final int MIN_INFORMATION = 3;
    private static final Properties RULES = EmailIndustryFilter.loadRules();
    private static final Set<String> VAGUE_WORDS = list("vague.words").collect(Collectors.toUnmodifiableSet());
    /** Single words from the industry and other-business lists, such as "payment" or "bakery". */
    private static final Set<String> BUSINESS_WORDS = RULES.stringPropertyNames().stream()
            .filter(key -> key.endsWith(".terms") || key.endsWith(".hints")).flatMap(VagueText::list)
            .collect(Collectors.toUnmodifiableSet());

    private VagueText() { }

    /** True when the text has too few words, besides the company's name, that say anything specific. */
    public static boolean isVague(String companyName, List<String> texts) {
        Set<String> informative = new LinkedHashSet<>();
        texts.forEach(text -> informative.addAll(words(text)));
        informative.removeAll(words(companyName));
        informative.removeIf(word -> word.length() < 3 || VAGUE_WORDS.contains(word));
        return informative.stream().mapToInt(word -> namesABusiness(word) ? 2 : 1).sum() < MIN_INFORMATION;
    }

    private static boolean namesABusiness(String word) {
        return BUSINESS_WORDS.contains(word) || word.endsWith("s") && BUSINESS_WORDS.contains(word.substring(0, word.length() - 1));
    }

    private static Stream<String> list(String key) {
        return Arrays.stream(RULES.getProperty(key, "").split(",")).map(String::trim);
    }

    private static List<String> words(String text) {
        return List.of((text == null ? "" : text).toLowerCase(Locale.ROOT).replaceAll("['\u2019]", "")
                .split("[^\\p{L}\\p{N}]+"));
    }
}
