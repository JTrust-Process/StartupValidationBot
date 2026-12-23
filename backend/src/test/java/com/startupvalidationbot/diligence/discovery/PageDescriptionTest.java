package com.startupvalidationbot.diligence.discovery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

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
}
