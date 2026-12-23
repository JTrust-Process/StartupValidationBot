package com.startupvalidationbot.radar.source;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PlainTextTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Sign in at https://evil.example/login now | Sign in at now",
            "Go to (HTTP://EVIL.EXAMPLE) or www.evil.example today | Go to ( or today",
            "Visit evil.example/login?a=b or evil.example:8080 | Visit or",
            "Visit evil.example today | Visit evil example today",
            "See evil.example. Or a.b.evil.example, or evil.co.uk! | See evil example. Or a b evil example, or evil co uk!",
            "Open evil.example./login or 203.0.113.9/login here | Open or here",
            "Write to help@evil.example or mailto:x@y.example please | Write to or please",
            "Call +1 (800) 555-0199 now | Call now",
            "Plus.Fan sells tickets | Plus Fan sells tickets",
            "Made in the U.S. since 2010 for $1.2M, e.g. 3.5x faster | Made in the U.S. since 2010 for $1.2M, e.g. 3.5x faster",
            "Fast, safe and 24/7 | Fast, safe and 24/7" })
    void removesWhatAMailAppWouldTurnIntoALink(String text, String expected) {
        assertThat(PlainText.withoutLinks(text)).isEqualTo(expected);
    }

    @Test
    void hiddenCharactersCannotDisguiseAnAddress() {
        assertThat(PlainText.withoutLinks("evil\u200b.\u2060example \u202egnp\u202c a\u2028b\u0007c")).isEqualTo("evil example gnp a b c");
        assertThat(PlainText.withoutLinks("evil\uff0eexample evil\u3002example")).isEqualTo("evil example evil. example");
        assertThat(PlainText.withoutLinks(null)).isEmpty();
    }
}
