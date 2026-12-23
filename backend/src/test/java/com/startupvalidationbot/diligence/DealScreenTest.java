package com.startupvalidationbot.diligence;

import static com.startupvalidationbot.diligence.DiligenceDomain.*;
import static com.startupvalidationbot.diligence.DealScreen.CheckType.*;
import static com.startupvalidationbot.diligence.DealScreen.Result.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Every company and figure here is made up. */
class DealScreenTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);
    private static final String SEC = "https://www.sec.gov/Archives/made-up.xml";
    private static final String LATEST = "MOST_RECENT_FISCAL_YEAR", PRIOR = "PRIOR_FISCAL_YEAR";

    @Test void healthyFiguresStillCannotReachTheTopGroupBecauseCashAndDoubtAreUnknown() {
        var deal = only(new Fixture(1));
        assertThat(results(deal)).containsExactly(UNKNOWN, UNKNOWN, UNKNOWN, CLEAR, CLEAR);
        assertThat(deal.group()).isEqualTo(DealScreen.Group.NOT_ENOUGH_INFORMATION);
        assertThat(deal.reason()).contains("2 clear, 0 warnings and 3 unknown");
        assertThat(check(deal, DEBT).explanation()).contains("was below cash", "recent cash, which is unknown");
    }
    @Test void noStoredFiguresReachTheTopGroupAndEveryDealWithWarningSignsHasAWarning() {
        String[] values = { null, "-5", "0", "1", "1000000", "900000000000" };
        for (String cash : values) for (String income : values) for (String revenue : values) for (String debt : values) {
            Fixture f = new Fixture(1);
            f.cash = cash; f.income = income; f.revenue = revenue; f.shortDebt = debt;
            var deal = only(f);
            assertThat(deal.group()).isNotEqualTo(DealScreen.Group.FEWEST_WARNING_SIGNS);
            if (deal.group() == DealScreen.Group.HAS_WARNING_SIGNS) assertThat(deal.checks(WARNING)).isNotEmpty();
            assertThat(result(deal, RECENT_CASH)).isNotEqualTo(CLEAR);
            assertThat(result(deal, DEBT)).isNotEqualTo(CLEAR);
            assertThat(result(deal, ACCOUNTANT_DOUBT)).isEqualTo(UNKNOWN);
        }
    }
    @Test void groupRuleNeedsFourClearIncludingBothEssentialsAndThreeKnownToRank() {
        assertThat(group(CLEAR, CLEAR, CLEAR, CLEAR, WARNING)).isEqualTo(DealScreen.Group.FEWEST_WARNING_SIGNS);
        assertThat(group(CLEAR, CLEAR, CLEAR, WARNING, UNKNOWN)).isEqualTo(DealScreen.Group.HAS_WARNING_SIGNS);
        assertThat(group(CLEAR, WARNING, CLEAR, CLEAR, CLEAR)).isEqualTo(DealScreen.Group.HAS_WARNING_SIGNS);
        assertThat(group(UNKNOWN, CLEAR, CLEAR, CLEAR, CLEAR)).isEqualTo(DealScreen.Group.HAS_WARNING_SIGNS);
        assertThat(group(UNKNOWN, UNKNOWN, CLEAR, CLEAR, UNKNOWN)).isEqualTo(DealScreen.Group.NOT_ENOUGH_INFORMATION);
    }
    @Test void missingFiguresAreUnknownAndCounted() {
        Fixture none = new Fixture(1); none.periods = List.of();
        Fixture partial = new Fixture(2); partial.priorRevenue = null; partial.longDebt = null;
        var screen = screen(none, partial);
        var empty = deal(screen, 1);
        assertThat(results(empty)).containsOnly(UNKNOWN);
        assertThat(empty.group()).isEqualTo(DealScreen.Group.NOT_ENOUGH_INFORMATION);
        assertThat(result(deal(screen, 2), REVENUE)).isEqualTo(UNKNOWN);
        assertThat(result(deal(screen, 2), DEBT)).isEqualTo(UNKNOWN);
        assertThat(screen.missing()).containsEntry(DealScreen.Fact.REVENUE, 1).containsEntry(DealScreen.Fact.PRIOR_REVENUE, 2)
                .containsEntry(DealScreen.Fact.LONG_TERM_DEBT, 2).containsEntry(DealScreen.Fact.RECENT_CASH, 2)
                .containsEntry(DealScreen.Fact.ACCOUNTANT_DOUBT, 2).containsEntry(DealScreen.Fact.PRICE, 2);
    }
    @Test void oneKnownDebtFigureCanWarnButNeverClear() {
        Fixture high = new Fixture(1); high.shortDebt = "2000000"; high.longDebt = null;
        assertThat(check(only(high), DEBT).explanation()).contains("at least $2,000,000 was not below");
        assertThat(result(only(high), DEBT)).isEqualTo(WARNING);
    }
    @Test void zeroIsAKnownFigureExceptForProfitWhereItUsuallyMeansBlank() {
        Fixture zero = new Fixture(1); zero.revenue = "0"; zero.cash = "0"; zero.shortDebt = "0"; zero.longDebt = "0"; zero.income = "0";
        assertThat(results(only(zero))).containsExactly(WARNING, UNKNOWN, WARNING, WARNING, UNKNOWN);
        Fixture debtFree = new Fixture(2); debtFree.shortDebt = "0"; debtFree.longDebt = "0";
        assertThat(result(only(debtFree), DEBT)).isEqualTo(UNKNOWN);
        Fixture firstSales = new Fixture(3); firstSales.priorRevenue = "0";
        assertThat(result(only(firstSales), REVENUE)).isEqualTo(CLEAR);
    }
    @Test void impossibleNegativesAreNotUsedAndAreExplained() {
        Fixture f = new Fixture(1); f.cash = "-10"; f.revenue = "-10"; f.shortDebt = "-10";
        var deal = only(f);
        assertThat(results(deal)).containsExactly(UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, CLEAR);
        assertThat(deal.notes()).filteredOn(n -> n.contains("recorded as a negative number")).hasSize(3);
    }
    @Test void equalFiguresAreNotAnImprovement() {
        Fixture f = new Fixture(1); f.priorRevenue = f.revenue; f.priorIncome = f.income; f.shortDebt = f.cash; f.longDebt = "0";
        assertThat(results(only(f))).containsExactly(UNKNOWN, UNKNOWN, WARNING, WARNING, WARNING);
    }
    @Test void lossesProfitsAndMissingMinusSignsAreToldApart() {
        Fixture profit = new Fixture(1); profit.income = "1000"; profit.priorIncome = null;
        assertThat(result(only(profit), LOSSES)).isEqualTo(CLEAR);
        Fixture fell = new Fixture(2); fell.priorIncome = "1000";
        assertThat(check(only(fell), LOSSES).explanation()).contains("did not shrink", "a profit of $1,000");
        Fixture unsigned = new Fixture(3); unsigned.income = "9000000";
        assertThat(result(only(unsigned), LOSSES)).isEqualTo(UNKNOWN);
        assertThat(only(unsigned).notes()).anyMatch(n -> n.contains("revenue does not support"));
    }
    @Test void yearEndCashOnlyWarnsAndCountsTheTimeSinceFiling() {
        Fixture low = new Fixture(1); low.cash = "50000"; low.income = "-240000";
        assertThat(result(only(low), RECENT_CASH)).isEqualTo(WARNING);
        // Ten months of cash, but the figures were filed five months ago.
        Fixture elapsed = new Fixture(2); elapsed.cash = "200000"; elapsed.income = "-240000"; elapsed.filed = TODAY.minusMonths(5);
        assertThat(result(only(elapsed), RECENT_CASH)).isEqualTo(WARNING);
        elapsed.filed = TODAY;
        assertThat(result(only(elapsed), RECENT_CASH)).isEqualTo(UNKNOWN);
    }
    @Test void staleOrUndatedFiguresAreNotUsed() {
        Fixture oldFiling = new Fixture(1); oldFiling.filed = TODAY.minusMonths(12).minusDays(1);
        Fixture oldYear = new Fixture(2); oldYear.latest = "2024"; oldYear.prior = "2023";
        Fixture oldEnd = new Fixture(3); oldEnd.end = TODAY.minusMonths(18).minusDays(1);
        Fixture undated = new Fixture(4); undated.filings = List.of();
        Fixture future = new Fixture(5); future.end = TODAY.plusDays(1);
        for (Fixture f : List.of(oldFiling, oldYear, oldEnd, undated, future)) {
            assertThat(results(only(f))).containsOnly(UNKNOWN);
            assertThat(only(f).notes()).isNotEmpty();
        }
        Fixture edge = new Fixture(6); edge.filed = TODAY.minusMonths(12);
        assertThat(result(only(edge), REVENUE)).isEqualTo(CLEAR);
        Fixture lastYear = new Fixture(7); lastYear.latest = "2025"; lastYear.prior = "2024";
        assertThat(result(only(lastYear), REVENUE)).isEqualTo(CLEAR);
    }
    @Test void yearsThatAreNotConsecutiveAreNotCompared() {
        Fixture gap = new Fixture(1); gap.latest = "2025"; gap.prior = "2023";
        assertThat(result(only(gap), REVENUE)).isEqualTo(UNKNOWN);
        assertThat(result(only(gap), LOSSES)).isEqualTo(UNKNOWN);
    }
    @Test void closedAndWrongCompanyDealsAreLeftOutButUnclearOnesStay() {
        Fixture ended = new Fixture(1); ended.status = "ENDED";
        Fixture withdrawn = new Fixture(2); withdrawn.status = "WITHDRAWN";
        Fixture expired = new Fixture(3); expired.deadline = TODAY.minusDays(1);
        Fixture completed = new Fixture(4); completed.completed = true;
        Fixture platformClosed = new Fixture(5); platformClosed.platformStatus = "CLOSED";
        Fixture rejected = new Fixture(6); rejected.match = "REJECTED";
        Fixture unclear = new Fixture(7); unclear.status = "UNKNOWN"; unclear.deadline = null; unclear.match = "LIKELY";
        Fixture lastDay = new Fixture(8); lastDay.deadline = TODAY;
        var screen = screen(ended, withdrawn, expired, completed, platformClosed, rejected, unclear, lastDay);
        assertThat(screen.deals()).extracting(DealScreen.Deal::packetId).containsExactly(7L, 8L);
        assertThat(screen.closedLeftOut()).isEqualTo(5);
        assertThat(screen.wrongCompanyLeftOut()).isEqualTo(1);
        assertThat(deal(screen, 7).notes()).anyMatch(n -> n.contains("not confirmed"));
    }
    @Test void amendmentUsesTheNewestFilingAndNeverBorrowsAnOmittedFigure() {
        Fixture f = new Fixture(1);
        f.filings = List.of(filing("old", "C", TODAY.minusDays(60)), filing("new", "C/A", TODAY.minusDays(5)));
        f.accession = "new";
        // Storage keeps the older filing's cash when the amendment omits it.
        f.evidence = List.of(evidence("old", "cash", f.cash), evidence("old", "revenue", "1"), evidence("new", "revenue", f.revenue));
        var deal = only(f);
        assertThat(deal.facts()).doesNotContainKey(DealScreen.Fact.YEAR_END_CASH).containsKey(DealScreen.Fact.REVENUE);
        assertThat(result(deal, DEBT)).isEqualTo(UNKNOWN);
        assertThat(deal.notes()).anyMatch(n -> n.contains("Year-end cash is missing from the latest filing"))
                .anyMatch(n -> n.contains("amended on " + TODAY.minusDays(5)));
    }
    @Test void aProgressUpdateWithoutFiguresNeitherErasesNorRefreshesThem() {
        Fixture f = new Fixture(1); f.accession = "update";
        f.filings = List.of(filing("a1", "C", TODAY.minusDays(30)), filing("update", "C-U", TODAY.minusDays(1)));
        f.evidence = List.of(evidence("a1", "cash", f.cash), evidence("a1", "revenue", f.revenue),
                evidence("a1", "revenue", f.priorRevenue, PRIOR));
        assertThat(only(f).facts()).containsKeys(DealScreen.Fact.YEAR_END_CASH, DealScreen.Fact.REVENUE);
        assertThat(result(only(f), REVENUE)).isEqualTo(CLEAR);
        assertThat(only(f).figuresDate()).contains("filed " + TODAY.minusDays(30));
        f.filings = List.of(filing("a1", "C", TODAY.minusMonths(13)), filing("update", "C-U", TODAY.minusDays(1)));
        assertThat(results(only(f))).containsOnly(UNKNOWN);
    }
    @Test void laterAmendmentIsFlaggedAndOldPriorYearIsNotComparedWithANewYear() {
        Fixture later = new Fixture(1);
        later.filings = List.of(filing("a1", "C", TODAY.minusDays(60)), filing("a2", "C/A", TODAY.minusDays(5)));
        assertThat(only(later).notes()).anyMatch(n -> n.contains("after these figures"));
        Fixture mixed = new Fixture(2);
        mixed.filings = List.of(filing("old", "C", TODAY.minusDays(300)), filing("new", "C/A", TODAY.minusDays(5)));
        mixed.periods = List.of(period(LATEST, "500", "-100", "1000", "new"), period(PRIOR, "100", "-200", "50", "old"));
        assertThat(result(only(mixed), REVENUE)).isEqualTo(UNKNOWN);
    }
    @Test void dealsSortByClearChecksAndTiesAreStableWhateverTheInputOrder() {
        Fixture weaker = new Fixture(1); weaker.name = "Aardvark"; weaker.priorRevenue = "9000000";
        Fixture b = new Fixture(2); b.name = "beta";
        Fixture a = new Fixture(3); a.name = "Alpha";
        Fixture sameName = new Fixture(4); sameName.name = "Alpha";
        for (Fixture f : List.of(weaker, b, a, sameName)) f.shortDebt = "2000000";
        Fixture unranked = new Fixture(5); unranked.name = "AAA"; unranked.periods = List.of();
        assertThat(screen(weaker, b, sameName, a, unranked).deals()).extracting(DealScreen.Deal::packetId).containsExactly(3L, 4L, 2L, 1L, 5L);
        assertThat(screen(unranked, a, sameName, b, weaker).deals()).extracting(DealScreen.Deal::packetId).containsExactly(3L, 4L, 2L, 1L, 5L);
    }
    @Test void pageEscapesStoredTextAndMakesNoRecommendation() {
        Fixture f = new Fixture(1); f.shortDebt = "2000000"; f.name = "<script>alert(1)</script>"; f.url = "https://evil.example/\"><b>";
        String page = DealScreenPage.render(screen(f));
        assertThat(page).contains("&lt;script&gt;", "Research, not advice", "Fewest warning signs (0)", "Has warning signs (1)", "Risks to weigh",
                "without its minus sign, it can show here as a profit")
                .doesNotContain("<script", "evil.example");
        assertThat(page.toLowerCase()).doesNotContain(" buy", "invest in");
    }
    @Test void onlyThePreviewUsesTheScreenSoEmailCannotShowIt() throws IOException {
        try (var files = Files.walk(Path.of("src/main/java"))) {
            var users = new ArrayList<String>();
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList())
                if (Files.readString(file).contains("DealScreen")) users.add(file.getFileName().toString());
            assertThat(users).containsExactlyInAnyOrder("DealScreen.java", "DealScreenPage.java", "DealScreenPreviewController.java");
        }
    }

    private static DealScreen.Group group(DealScreen.Result... results) {
        var checks = new ArrayList<DealScreen.Check>();
        for (int i = 0; i < results.length; i++) checks.add(new DealScreen.Check(DealScreen.CheckType.values()[i], results[i], ""));
        return DealScreen.group(checks);
    }
    private static DealScreen.Screen screen(Fixture... fixtures) {
        return DealScreen.screen(Arrays.stream(fixtures).map(Fixture::input).toList(), 0, TODAY);
    }
    private static DealScreen.Deal only(Fixture fixture) { return screen(fixture).deals().get(0); }
    private static DealScreen.Deal deal(DealScreen.Screen screen, long id) {
        return screen.deals().stream().filter(d -> d.packetId() == id).findFirst().orElseThrow();
    }
    private static List<DealScreen.Result> results(DealScreen.Deal deal) { return deal.checks().stream().map(DealScreen.Check::result).toList(); }
    private static DealScreen.Check check(DealScreen.Deal deal, DealScreen.CheckType type) {
        return deal.checks().stream().filter(c -> c.type() == type).findFirst().orElseThrow();
    }
    private static DealScreen.Result result(DealScreen.Deal deal, DealScreen.CheckType type) { return check(deal, type).result(); }
    private static ResearchTriage.Filing filing(String accession, String form, LocalDate date) {
        return new ResearchTriage.Filing(accession, form, date, SEC);
    }
    private static Evidence evidence(String accession, String key, String value) { return evidence(accession, key, value, LATEST); }
    private static Evidence evidence(String accession, String key, String value, String period) {
        return new Evidence(1, "SEC_EDGAR", SEC, "SEC", key, value, period, EvidenceClassification.SEC_FILED_FACT,
                TODAY.atStartOfDay(), 95, "Filed", Map.of("accessionNumber", accession));
    }
    private static FinancialPeriod period(String label, String revenue, String income, String cash, String accession) {
        return new FinancialPeriod(label, number(revenue), null, number(income), number(cash), null, null, null, null, null, accession, SEC);
    }
    private static BigDecimal number(String value) { return value == null ? null : new BigDecimal(value); }

    private static class Fixture {
        final long id;
        String name, status = "ACTIVE", match = "CONFIRMED", platformStatus, url = SEC, accession = "a1", latest = LATEST, prior = PRIOR;
        String revenue = "800000", priorRevenue = "300000", income = "-400000", priorIncome = "-600000", cash = "1500000",
                shortDebt = "10000", longDebt = "20000";
        boolean completed;
        LocalDate deadline = TODAY.plusDays(90), filed = TODAY.minusDays(30), end;
        List<ResearchTriage.Filing> filings;
        List<Evidence> evidence = List.of();
        List<FinancialPeriod> periods;
        Fixture(long id) { this.id = id; this.name = "Company " + id; }
        ResearchTriage.Input input() {
            var figures = periods != null ? periods : List.of(
                    new FinancialPeriod(latest, number(revenue), null, number(income), number(cash), null, null, number(shortDebt),
                            number(longDebt), null, accession, SEC, null, null, null, null, end),
                    period(prior, priorRevenue, priorIncome, null, accession));
            Packet packet = new Packet(id, id, name, id, "Wefunder", null, url, PacketStatus.PARTIAL, match, 65, 95, "",
                    List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), null, null, null, "SAFE",
                    null, null, null, null, null, deadline, evidence, figures, null, null, platformStatus, "SEC_CONFIRMED", "SEC",
                    platformStatus == null ? Map.of() : Map.of("platformStatus",
                            new TermProvenance("WEFUNDER", SEC, EvidenceClassification.PLATFORM_ISSUER_CLAIM)));
            return new ResearchTriage.Input(packet, status, match, 95, null, completed, null, null,
                    filings != null ? filings : List.of(filing("a1", "C", filed)));
        }
    }
}
