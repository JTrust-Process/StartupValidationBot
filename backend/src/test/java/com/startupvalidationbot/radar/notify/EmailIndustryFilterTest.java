package com.startupvalidationbot.radar.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.startupvalidationbot.radar.RadarDomain.Analysis;
import com.startupvalidationbot.radar.RadarDomain.Company;
import com.startupvalidationbot.radar.notify.EmailIndustryFilter.Outcome;

class EmailIndustryFilterTest {
    private static final Map<String, Outcome> LABELS = Map.of("IN", Outcome.INCLUDED, "OUT", Outcome.OTHER_INDUSTRY,
            "UNKNOWN", Outcome.NOT_ENOUGH_INFORMATION, "AD", Outcome.PROMOTIONAL);
    private final EmailIndustryFilter filter = new EmailIndustryFilter("");

    record Sample(String label, String name, List<String> categories, String description) { }

    /** Known mistakes on the hard set. A change here must be a deliberate trade, so it fails the test. */
    private static final List<String> WRONGLY_INCLUDED = List.of("Tender Hooks", "Mint Condition");

    @Test void ordinaryCompaniesAreSortedCorrectly() throws IOException {
        for (String set : List.of("tuning", "holdout")) {
            for (Sample sample : samples(set)) {
                assertThat(decide(sample).outcome()).as(sample.name()).isEqualTo(LABELS.get(sample.label()));
            }
        }
    }

    /** Wanted companies the word lists still miss. Nothing unwanted is let in, and every slogan is recognised. */
    @Test void examplesWrittenForTheReviewMakeOnlyTheKnownMistakes() throws IOException {
        List<String> missed = new ArrayList<>();
        for (String set : List.of("fresh", "indirect")) {
            for (Sample sample : samples(set)) {
                Outcome outcome = decide(sample).outcome();
                if (sample.label().equals("IN") && outcome != Outcome.INCLUDED) missed.add(sample.name());
                if (sample.label().equals("OUT")) assertThat(outcome).as(sample.name()).isNotEqualTo(Outcome.INCLUDED);
                if (sample.label().equals("UNKNOWN")) assertThat(outcome).as(sample.name()).isEqualTo(Outcome.NOT_ENOUGH_INFORMATION);
            }
        }
        assertThat(missed).containsExactly("Fernhollow Pay", "Brightacre", "Payloom", "Farwatch", "Halyard Logistics Command",
                "Appleton Pickers", "Regolith Supply", "Hazelgate", "Corbel Finance", "Drachma Lane", "Nightjar", "Cobble Trust");
    }

    /** Written and scored before and after one pass on the fintech words. Records what still goes wrong. */
    @Test void fintechExamplesMakeOnlyTheKnownMistakes() throws IOException {
        List<String> missed = new ArrayList<>();
        List<String> wronglyIncluded = new ArrayList<>();
        for (Sample sample : samples("fintech")) {
            boolean wanted = sample.label().equals("IN");
            boolean actual = decide(sample).included();
            if (wanted && !actual) missed.add(sample.name());
            if (!wanted && actual) wronglyIncluded.add(sample.name());
        }
        assertThat(missed).containsExactly("Ambergate", "Zindel", "Climbwell", "Fennimore Markets", "Tidemark Escrow", "Cavendish Cover",
                "Sundew", "Dovetail Ledger", "Quayside", "Bramble Wealth", "Nettleford", "Winslow Funds");
        assertThat(wronglyIncluded).isEmpty();
    }

    /** Ordinary fuel stations, installers, clinics and gyms stay out. The missed companies are known. */
    @Test void energyAndBiotechExamplesMakeOnlyTheKnownMistakes() throws IOException {
        List<String> missed = new ArrayList<>();
        for (Sample sample : samples("energy-biotech")) {
            boolean included = decide(sample).included();
            if (sample.label().equals("IN") && !included) missed.add(sample.name());
            if (sample.label().equals("OUT")) assertThat(included).as(sample.name()).isFalse();
        }
        assertThat(missed).containsExactly("Curbwell", "Tern Island Power", "Brightmeter", "Karst Carbon", "Osprey Vaccines",
                "Opal Regenerative", "Quillon");
    }

    @Test void hardCasesMakeOnlyTheKnownMistakes() throws IOException {
        List<String> excluded = new ArrayList<>();
        List<String> included = new ArrayList<>();
        for (Sample sample : samples("challenge")) {
            boolean wanted = sample.label().equals("IN");
            boolean actual = decide(sample).included();
            if (wanted && !actual) excluded.add(sample.name());
            if (!wanted && actual) included.add(sample.name());
        }
        assertThat(excluded).isEmpty();
        assertThat(included).containsExactlyElementsOf(WRONGLY_INCLUDED);
    }

    @Test void aShopListingEveryIndustryIsStillAShop() {
        assertThat(filter.classify("Morning Ring", List.of(), List.of("AI, blockchain and robotics. We sell doughnuts and coffee.")).included()).isFalse();
    }

    @Test void broadInterestWordsAreNotEnough() {
        assertThat(filter.classify("Deskly", List.of("Software"),
                List.of("A platform and marketplace application with workflow automation for enterprise teams.")).outcome())
                .isEqualTo(Outcome.OTHER_INDUSTRY);
    }

    @Test void industryWordsOnlyMatchWholeWords() {
        assertThat(filter.classify("Maintain", List.of(), List.of("Retail email tools that explain and obtain trails.")).outcome())
                .isEqualTo(Outcome.OTHER_INDUSTRY);
    }

    @Test void industriesCanBeNarrowedAndUnknownNamesNeverWidenOrBreakThem() {
        var onlyAi = new EmailIndustryFilter("ai, not-an-industry");
        assertThat(onlyAi.industryLabels()).containsExactly("AI");
        assertThat(onlyAi.classify("Wick", List.of(), List.of("Satellites that watch forest fires from orbit.")).included()).isFalse();
        assertThat(filter.industryLabels()).hasSize(9);
    }

    @Test void deterministicAnalysisAddsNoEvidenceButAnAiAnalysisDoes() {
        var company = new Company(1L, "Tamsin LLC", null, null,
                "SEC-filed Regulation Crowdfunding issuer.", "Unknown", List.of("Reg CF"), null, null, List.of(),
                40, 40, "", 1, null, null, false, false);
        assertThat(filter.classify(company, analysis("DETERMINISTIC"), null).outcome()).isEqualTo(Outcome.NOT_ENOUGH_INFORMATION);
        assertThat(filter.classify(company, analysis("HYBRID"), null).industries()).containsExactly("Space");
        assertThat(filter.classify(company, null, "Tamsin: satellites for farmers").industries()).containsExactly("Space");
    }

    private static Analysis analysis(String origin) {
        var analysis = mock(Analysis.class);
        when(analysis.analysisOrigin()).thenReturn(origin);
        when(analysis.sector()).thenReturn("Unknown");
        when(analysis.summary()).thenReturn("Tamsin builds small satellites that measure soil moisture.");
        return analysis;
    }

    private EmailIndustryFilter.Decision decide(Sample sample) {
        return filter.classify(sample.name(), sample.categories(), List.of(sample.description()));
    }

    static List<Sample> samples(String set) throws IOException {
        List<Sample> samples = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(EmailIndustryFilterTest.class
                .getResourceAsStream("/email-industry-samples/" + set + ".tsv"), StandardCharsets.UTF_8))) {
            for (String line : reader.lines().toList()) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] cells = line.split("\t", -1);
                samples.add(new Sample(cells[0], cells[1], List.of(cells[2].split(", ")), cells[3]));
            }
        }
        return samples;
    }
}
