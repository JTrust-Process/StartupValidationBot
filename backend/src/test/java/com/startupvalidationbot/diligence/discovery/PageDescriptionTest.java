package com.startupvalidationbot.diligence.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.startupvalidationbot.offering.ExplicitCampaignLinks;

class PageDescriptionTest {
    @Test
    void readsDescriptionTitleAndHeadingInAnyAttributeOrder() {
        assertThat(PageDescription.from("""
                <title>Acme | Payment APIs</title><!-- <title>old</title> -->
                <meta content='Acme helps banks spot fraud &amp; move money' name="description">
                <meta property="og:description" content="Shorter text">
                <h1>Payments, <b>without fraud</b></h1>"""))
                .isEqualTo("Acme helps banks spot fraud & move money. Acme. Payment APIs. Payments, without fraud.");
    }

    @Test
    void fallsBackToTheSocialDescription() {
        assertThat(PageDescription.from("<meta property='og:description' content='Drones that inspect bridges.'>"))
                .isEqualTo("Drones that inspect bridges.");
    }

    @Test
    void dropsWhatTheFundingPlatformSaysAboutItself() {
        assertThat(PageDescription.from("""
                <title>Invest in Acme | Connect all payment apps | Wefunder, Home of the Community Round</title>
                <meta name="description" content="Connect all payment apps. Acme is raising on Wefunder. Invest and follow updates from the team.">"""))
                .isEqualTo("Connect all payment apps. Acme. Connect all payment apps.");
        assertThat(PageDescription.from("<title>Acme \u2014 Republic</title><meta name='description' "
                + "content='Acme \u2013 Wireless charging for vehicles \u2013 is now accepting investments on Republic.'>"))
                .isEqualTo("Acme. Wireless charging for vehicles.");
        assertThat(PageDescription.from("<title>StartEngine | Equity crowdfunding on StartEngine</title>")).isNull();
    }

    @Test
    void pagesThatAreNotTheCompanyGiveNothing() {
        assertThat(PageDescription.from("<title>acme.com</title><h1>This domain is for sale</h1>")).isNull();
        assertThat(PageDescription.from("<title>Acme</title><h1>AI robots coming soon</h1>")).isNull();
        assertThat(PageDescription.from("<script>var a='<title>AI</title>'</script>")).isNull();
        assertThat(PageDescription.from(null)).isNull();
    }

    @Test
    void textIsPlainAndBounded() {
        String text = PageDescription.from("<title>&lt;img src=x onerror=alert(1)&gt; " + "word ".repeat(200) + "</title>");
        assertThat(text).doesNotContain("<", ">").hasSizeLessThanOrEqualTo(400);
    }

    @Test
    void aNameAloneIsNotADescription() {
        assertThat(PageDescription.combine("Acme Robotics, Inc.", "Acme Robotics.", null)).isNull();
        assertThat(PageDescription.combine("Acme", "Robots for warehouse picking.", "Robots for warehouse picking."))
                .isEqualTo("Robots for warehouse picking.");
    }

    /** Full 1 MB pages, the most the reader accepts. Each of these overflowed the stack or ran for minutes. */
    @ParameterizedTest
    @ValueSource(strings = { "<!--", "<svg>", "<title>", "<h1>", "<script>", "<noscript>", "<", "<a ", "<a href=\"",
            "<a href='x' ", "<meta ", "<meta content='", "<meta content=a ", "</", "</title", "&lt;", "a ", "a.", "a@" })
    void hostilePagesAreReadQuickly(String repeated) {
        String filler = repeated.repeat(1_000_000 / repeated.length());
        for (String html : List.of(filler, "<title>" + filler + "</title>", "<h1>" + filler,
                "<meta name='description' content=" + filler + ">", "<meta name='description' content=\"" + filler + "\">")) {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                PageDescription.from(html);
                ExplicitCampaignLinks.outboundAnchors(html);
            });
        }
    }

    /** Java lowercases a long run of this letter very slowly. */
    @ParameterizedTest
    @ValueSource(strings = { "<a", "</a", "<a ", "<meta ", "<meta name='", "<meta name='description' content='", "<title>", "<a href='" })
    void veryLongNamesAreReadQuickly(String start) {
        String html = start + "\u0130".repeat(1_000_000);
        for (String page : List.of(html, html + ">", html + "'>", html + "</title>")) {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> { PageDescription.from(page); });
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> { ExplicitCampaignLinks.outboundAnchors(page); });
        }
    }

    @Test
    void readsUnquotedAttributesAndTextBeforeABrokenEnding() {
        assertThat(PageDescription.from("<META NAME=description content=\"We build drones for farms\"><!-- never closed"))
                .isEqualTo("We build drones for farms.");
        assertThat(PageDescription.from("<svg><title>Icon</title></svg><title>Bridge inspection drones</title>"))
                .isEqualTo("Bridge inspection drones.");
    }

    @Test
    void pageTextCannotPutALinkInTheEmail() {
        assertThat(PageDescription.from("<meta name='description' content='Your account is locked. "
                + "Sign in at https&#58;//evil.example/login or evil.example'>"))
                .isEqualTo("Your account is locked. Sign in at or evil example.");
    }

    @Test
    void aSloganIsNotADescription() {
        assertThat(PageDescription.combine("Acme", "Welcome to our official website. The future starts here.")).isNull();
        assertThat(PageDescription.combine("Acme", "Connect all payment apps, seamlessly.")).isNotNull();
    }
}
