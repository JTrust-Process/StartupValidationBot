package com.startupvalidationbot.diligence;

import static com.startupvalidationbot.diligence.DiligenceDomain.*;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Preview-only sorting of open deals by five basic money checks. A fact that is missing, too old or
 * implausible is unknown, and unknown never counts as clear. This is not a prediction of returns.
 */
public final class DealScreen {
    static final int SAFE_CASH_MONTHS = 6;
    static final int MAX_YEAR_END_AGE_MONTHS = 18;
    static final int MAX_FILING_AGE_MONTHS = 12;
    private static final double DAYS_PER_MONTH = 365.25 / 12;
    private static final Pattern YEAR = Pattern.compile("(?:FY)?\\s?((?:19|20)\\d{2})");
    private static final Set<String> FIGURES = Set.of("revenue", "net_income", "cash", "short_term_debt", "long_term_debt");
    private static final String PRIOR = "PRIOR_FISCAL_YEAR";

    private DealScreen() { }

    public enum Group {
        FEWEST_WARNING_SIGNS("Fewest warning signs"), HAS_WARNING_SIGNS("Has warning signs"),
        NOT_ENOUGH_INFORMATION("Not enough information");
        private final String label;
        Group(String label) { this.label = label; }
        public String label() { return label; }
    }
    public enum Result { CLEAR, WARNING, UNKNOWN }
    public enum CheckType { RECENT_CASH, ACCOUNTANT_DOUBT, DEBT, REVENUE, LOSSES }
    public enum Fact {
        REVENUE("Revenue, latest year"), PRIOR_REVENUE("Revenue, year before"),
        NET_INCOME("Profit or loss, latest year"), PRIOR_NET_INCOME("Profit or loss, year before"),
        SHORT_TERM_DEBT("Short-term debt"), LONG_TERM_DEBT("Long-term debt"), YEAR_END_CASH("Year-end cash"),
        RECENT_CASH("Recent cash"), ACCOUNTANT_DOUBT("Accountant's doubt about staying in business"),
        PRICE("Price compared with revenue"), AUDIT_LEVEL("Whether the accounts were audited"),
        STILL_OPEN("Confirmation that the deal is still open");
        private final String label;
        Fact(String label) { this.label = label; }
        public String label() { return label; }
    }
    /** Not stored by the bot, or outside this preview's scope. */
    static final Set<Fact> NOT_COLLECTED = Set.copyOf(EnumSet.range(Fact.RECENT_CASH, Fact.STILL_OPEN));

    public record Check(CheckType type, Result result, String explanation) { }
    public record Deal(long packetId, String companyName, LocalDate deadline, String secFilingUrl, String figuresDate,
            Map<Fact, BigDecimal> facts, Group group, String reason, List<Check> checks, List<String> notes, Set<Fact> missing) {
        List<Check> checks(Result result) { return checks.stream().filter(c -> c.result() == result).toList(); }
    }
    public record Screen(LocalDate asOf, List<Deal> deals, Map<Fact, Integer> missing,
            int closedLeftOut, int wrongCompanyLeftOut, int otherIndustriesLeftOut) { }

    /** Inputs must already be limited to the industries the owner follows; the number removed is only reported. */
    public static Screen screen(List<ResearchTriage.Input> inputs, int otherIndustriesLeftOut, LocalDate today) {
        List<ResearchTriage.Input> open = inputs.stream().filter(input -> !closed(input, today)).toList();
        List<Deal> deals = open.stream().filter(input -> !wrongCompany(input)).map(input -> deal(input, today)).sorted(order()).toList();
        var missing = new EnumMap<Fact, Integer>(Fact.class);
        for (Fact fact : Fact.values()) missing.put(fact, (int) deals.stream().filter(d -> d.missing().contains(fact)).count());
        return new Screen(today, deals, missing, inputs.size() - open.size(), open.size() - deals.size(), otherIndustriesLeftOut);
    }

    static boolean closed(ResearchTriage.Input input, LocalDate today) {
        return switch (ResearchTriage.lifecycle(input, today)) {
            case ENDED, WITHDRAWN, TERMINATED -> true;
            case ACTIVE, POSSIBLY_ACTIVE, UNKNOWN -> false;
        };
    }

    static boolean wrongCompany(ResearchTriage.Input input) { return "REJECTED".equals(input.matchStatus()); }

    /** Recent cash would break ties, but it is never known here, so ties are listed by name and then id. */
    private static Comparator<Deal> order() {
        return Comparator.comparing(Deal::group)
                .thenComparingInt(d -> d.group() == Group.NOT_ENOUGH_INFORMATION ? 0 : -d.checks(Result.CLEAR).size())
                .thenComparing(Deal::companyName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                .thenComparingLong(Deal::packetId);
    }

    static Group group(List<Check> checks) {
        long clear = checks.stream().filter(c -> c.result() == Result.CLEAR).count();
        long known = checks.stream().filter(c -> c.result() != Result.UNKNOWN).count();
        boolean essentialsClear = checks.stream().filter(c -> c.type() == CheckType.RECENT_CASH || c.type() == CheckType.ACCOUNTANT_DOUBT)
                .filter(c -> c.result() == Result.CLEAR).count() == 2;
        if (clear >= 4 && essentialsClear) return Group.FEWEST_WARNING_SIGNS;
        return known >= 3 ? Group.HAS_WARNING_SIGNS : Group.NOT_ENOUGH_INFORMATION;
    }

    private static Deal deal(ResearchTriage.Input input, LocalDate today) {
        Packet p = input.packet();
        var notes = new ArrayList<String>();
        Figures figures = figures(input, today, notes);
        Map<Fact, BigDecimal> f = figures.facts();
        List<Check> checks = List.of(cash(f, figures.newestYearEnd(), today),
                new Check(CheckType.ACCOUNTANT_DOUBT, Result.UNKNOWN,
                        "Whether the accountant doubts the company can stay in business is not checked by the bot."),
                debt(f), revenue(f), losses(f));
        var missing = EnumSet.allOf(Fact.class);
        missing.removeAll(f.keySet());
        if (!"CONFIRMED".equals(input.matchStatus())) notes.add("The match between this filing and the company is not confirmed.");
        Group group = group(checks);
        return new Deal(p.id(), p.companyName(), p.deadline(), p.secFilingUrl(), figures.description(), f, group,
                reason(group, checks), checks, List.copyOf(notes), missing);
    }

    private static String reason(Group group, List<Check> checks) {
        long clear = checks.stream().filter(c -> c.result() == Result.CLEAR).count();
        long warnings = checks.stream().filter(c -> c.result() == Result.WARNING).count();
        String counts = "Of 5 checks, " + clear + " clear, " + warnings + (warnings == 1 ? " warning and " : " warnings and ")
                + (5 - clear - warnings) + " unknown. ";
        return counts + switch (group) {
            case FEWEST_WARNING_SIGNS -> "Recent cash and the accountant's report were both checked and clear.";
            case NOT_ENOUGH_INFORMATION -> "Fewer than 3 checks are known, so it is listed but not ranked.";
            case HAS_WARNING_SIGNS -> "It cannot move up while recent cash and the accountant's report are not both known and clear.";
        };
    }

    /** Year-end cash can only warn. It never shows that a company has enough cash today. */
    private static Check cash(Map<Fact, BigDecimal> f, LocalDate newestYearEnd, LocalDate today) {
        BigDecimal cash = f.get(Fact.YEAR_END_CASH), income = f.get(Fact.NET_INCOME);
        if (cash != null && cash.signum() == 0) return new Check(CheckType.RECENT_CASH, Result.WARNING,
                "It reported no cash at year-end. Recent cash is unknown.");
        if (cash != null && income != null && income.signum() < 0 && newestYearEnd != null) {
            double months = cash.doubleValue() / (income.negate().doubleValue() / 12)
                    - ChronoUnit.DAYS.between(newestYearEnd, today) / DAYS_PER_MONTH;
            if (months < SAFE_CASH_MONTHS) return new Check(CheckType.RECENT_CASH, Result.WARNING, "Year-end cash of " + money(cash)
                    + " would last less than " + SAFE_CASH_MONTHS + " more months at last year's loss, unless it has raised money since. Recent cash is unknown.");
        }
        return new Check(CheckType.RECENT_CASH, Result.UNKNOWN, "Recent cash is unknown. Year-end cash cannot show that it has enough today.");
    }

    /** Compared with year-end cash, which may be spent by now, so this can warn but never clear. */
    private static Check debt(Map<Fact, BigDecimal> f) {
        BigDecimal cash = f.get(Fact.YEAR_END_CASH), shortTerm = f.get(Fact.SHORT_TERM_DEBT), longTerm = f.get(Fact.LONG_TERM_DEBT);
        BigDecimal known = zeroIfNull(shortTerm).add(zeroIfNull(longTerm));
        boolean complete = shortTerm != null && longTerm != null;
        if (cash == null || !complete && known.compareTo(cash) < 0 || shortTerm == null && longTerm == null)
            return new Check(CheckType.DEBT, Result.UNKNOWN, "Debt cannot be compared with cash because a figure is missing.");
        if (known.compareTo(cash) < 0) return new Check(CheckType.DEBT, Result.UNKNOWN, "Debt of " + money(known)
                + " was below cash of " + money(cash) + " at year-end, but whether it still is depends on recent cash, which is unknown.");
        return new Check(CheckType.DEBT, Result.WARNING, "Debt of " + (complete ? "" : "at least ")
                + money(known) + " was not below cash of " + money(cash) + " at year-end.");
    }

    private static Check revenue(Map<Fact, BigDecimal> f) {
        BigDecimal now = f.get(Fact.REVENUE), before = f.get(Fact.PRIOR_REVENUE);
        if (now != null && now.signum() == 0) return new Check(CheckType.REVENUE, Result.WARNING, "It reported no revenue in its latest year.");
        if (now == null || before == null) return new Check(CheckType.REVENUE, Result.UNKNOWN,
                "Revenue growth is unknown because a figure is missing.");
        boolean grew = now.compareTo(before) > 0;
        return new Check(CheckType.REVENUE, grew ? Result.CLEAR : Result.WARNING, "Revenue " + (grew ? "grew" : "did not grow")
                + ": " + money(now) + ", against " + money(before) + " the year before.");
    }

    private static Check losses(Map<Fact, BigDecimal> f) {
        BigDecimal now = f.get(Fact.NET_INCOME), before = f.get(Fact.PRIOR_NET_INCOME);
        if (now != null && now.signum() > 0) return new Check(CheckType.LOSSES, Result.CLEAR, "It reported a profit of " + money(now) + ".");
        if (now == null || before == null) return new Check(CheckType.LOSSES, Result.UNKNOWN,
                "The change in losses is unknown because a figure is missing.");
        boolean shrank = now.compareTo(before) > 0;
        return new Check(CheckType.LOSSES, shrank ? Result.CLEAR : Result.WARNING, "Its loss " + (shrank ? "shrank" : "did not shrink")
                + ": " + money(now.negate()) + ", against " + (before.signum() > 0 ? "a profit of " + money(before) : money(before.negate())) + " the year before.");
    }

    /** newestYearEnd is the latest date the financial year can have ended, so time elapsed is never overstated. */
    private record Figures(Map<Fact, BigDecimal> facts, LocalDate newestYearEnd, String description) { }

    private static Figures figures(ResearchTriage.Input input, LocalDate today, List<String> notes) {
        List<FinancialPeriod> periods = input.packet().financials();
        FinancialPeriod latest = periods.stream().filter(p -> !PRIOR.equals(p.period()))
                .max(Comparator.comparing((FinancialPeriod p) -> filedAt(input, p), Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(p -> source(input, p), Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparingInt(p -> year(p.period()))).orElse(null);
        if (latest == null) return new Figures(Map.of(), null, "No yearly figures are stored.");
        LocalDate filed = filedAt(input, latest);
        LocalDate end = newestYearEnd(latest, filed);
        if (end == null || end.isAfter(today) || filed != null && filed.isAfter(today)) {
            notes.add("The bot cannot tell how old the stored figures are, so they are not used.");
            return new Figures(Map.of(), null, "The date of the stored figures is unknown.");
        }
        int year = year(latest.period());
        boolean endStated = latest.periodEndingDate() != null || year > 0;
        String description = latest.periodEndingDate() != null ? "Figures for the year ended " + end + "."
                : year > 0 ? "Figures for the " + year + " financial year." : "Figures filed " + filed + "; the filing data does not give the year-end.";
        boolean stale = endStated && end.isBefore(today.minusMonths(MAX_YEAR_END_AGE_MONTHS))
                || !endStated && filed.isBefore(today.minusMonths(MAX_FILING_AGE_MONTHS));
        if (stale) {
            notes.add("The stored figures are too old to use.");
            return new Figures(Map.of(), null, description);
        }
        LocalDate amended = input.filings().stream().filter(x -> x.form() != null && x.form().endsWith("/A") && x.filedAt() != null
                && !x.filedAt().isAfter(today)).map(ResearchTriage.Filing::filedAt).max(Comparator.naturalOrder()).orElse(null);
        if (amended != null) notes.add(filed == null || amended.isAfter(filed)
                ? "The filing was amended on " + amended + ", after these figures. Check for newer ones."
                : "The filing was amended on " + amended + ".");

        FinancialPeriod before = periods.stream().filter(p -> precedes(input, p, latest)).findFirst().orElse(null);
        var facts = new EnumMap<Fact, BigDecimal>(Fact.class);
        put(facts, Fact.REVENUE, input, latest, "revenue", latest.revenue(), notes);
        put(facts, Fact.YEAR_END_CASH, input, latest, "cash", latest.cash(), notes);
        put(facts, Fact.SHORT_TERM_DEBT, input, latest, "short_term_debt", latest.shortTermDebt(), notes);
        put(facts, Fact.LONG_TERM_DEBT, input, latest, "long_term_debt", latest.longTermDebt(), notes);
        putIncome(facts, Fact.NET_INCOME, Fact.REVENUE, input, latest, notes);
        if (before != null) {
            put(facts, Fact.PRIOR_REVENUE, input, before, "revenue", before.revenue(), notes);
            putIncome(facts, Fact.PRIOR_NET_INCOME, Fact.PRIOR_REVENUE, input, before, notes);
        }
        return new Figures(facts, end, description);
    }

    /** "Prior year" only means something next to the "most recent year" from the same filing. */
    private static boolean precedes(ResearchTriage.Input input, FinancialPeriod candidate, FinancialPeriod latest) {
        int year = year(latest.period());
        return year > 0 ? year(candidate.period()) == year - 1
                : PRIOR.equals(candidate.period()) && Objects.equals(source(input, candidate), source(input, latest));
    }

    private static void put(Map<Fact, BigDecimal> facts, Fact fact, ResearchTriage.Input input, FinancialPeriod period,
            String key, BigDecimal value, List<String> notes) {
        if (value == null) return;
        if (value.signum() < 0) notes.add(fact.label() + " is recorded as a negative number, so it is not used.");
        else if (carriedOver(input, period, key)) notes.add(fact.label() + " is missing from the latest filing and is not taken from an older one.");
        else facts.put(fact, value);
    }

    /** Some filers leave out the minus sign on a loss, so a profit is used only when revenue makes it possible. */
    private static void putIncome(Map<Fact, BigDecimal> facts, Fact fact, Fact revenueFact, ResearchTriage.Input input,
            FinancialPeriod period, List<String> notes) {
        BigDecimal value = period.netIncome(), revenue = facts.get(revenueFact);
        if (value == null) return;
        if (value.signum() == 0) notes.add(fact.label() + " is recorded as exactly zero, which often means it was left blank, so it is not used.");
        else if (value.signum() > 0 && (revenue == null || value.compareTo(revenue) > 0))
            notes.add(fact.label() + " is recorded as a profit that revenue does not support, so it is not used.");
        else if (carriedOver(input, period, "net_income")) notes.add(fact.label() + " is missing from the latest filing and is not taken from an older one.");
        else facts.put(fact, value);
    }

    /**
     * A stored period is stamped with the offering's newest filing even when its figures came from an older one. The
     * filed evidence keeps the true filing for each figure, so that decides which filing a period belongs to.
     */
    private static String source(ResearchTriage.Input input, FinancialPeriod period) {
        return filedFigures(input, period).map(DealScreen::accession)
                .max(Comparator.comparing((String accession) -> filedAt(input, accession), Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(Comparator.naturalOrder())).orElse(period.sourceAccessionNumber());
    }

    /** True when only an older filing gave this figure, so it must not be mixed with the newer ones. */
    private static boolean carriedOver(ResearchTriage.Input input, FinancialPeriod period, String key) {
        List<String> accessions = filedFigures(input, period).filter(e -> key.equals(e.factKey())).map(DealScreen::accession).toList();
        return !accessions.isEmpty() && !accessions.contains(source(input, period));
    }

    private static Stream<Evidence> filedFigures(ResearchTriage.Input input, FinancialPeriod period) {
        return input.packet().evidence().stream().filter(e -> e.classification() == EvidenceClassification.SEC_FILED_FACT
                && FIGURES.contains(e.factKey()) && Objects.equals(period.period(), e.period()) && accession(e) != null);
    }

    private static String accession(Evidence evidence) {
        Object accession = evidence.metadata().get("accessionNumber");
        return accession == null ? null : accession.toString();
    }

    private static LocalDate filedAt(ResearchTriage.Input input, FinancialPeriod period) { return filedAt(input, source(input, period)); }

    private static LocalDate filedAt(ResearchTriage.Input input, String accession) {
        return input.filings().stream().filter(f -> f.accession() != null && f.accession().equals(accession))
                .map(ResearchTriage.Filing::filedAt).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static LocalDate newestYearEnd(FinancialPeriod period, LocalDate filed) {
        if (period.periodEndingDate() != null) return period.periodEndingDate();
        int year = year(period.period());
        if (year == 0) return filed;
        LocalDate lastDay = LocalDate.of(year, 12, 31);
        return filed != null && filed.isBefore(lastDay) ? filed : lastDay;
    }

    private static int year(String period) {
        Matcher match = YEAR.matcher(period == null ? "" : period);
        return match.matches() ? Integer.parseInt(match.group(1)) : 0;
    }

    private static BigDecimal zeroIfNull(BigDecimal value) { return value == null ? BigDecimal.ZERO : value; }

    static String money(BigDecimal value) {
        NumberFormat format = NumberFormat.getCurrencyInstance(Locale.US);
        format.setMaximumFractionDigits(0);
        return format.format(value);
    }
}
