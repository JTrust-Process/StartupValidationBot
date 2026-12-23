package com.startupvalidationbot.diligence;

import static org.springframework.web.util.HtmlUtils.htmlEscape;

import java.math.BigDecimal;
import java.util.List;

import com.startupvalidationbot.diligence.DealScreen.Deal;
import com.startupvalidationbot.diligence.DealScreen.Fact;
import com.startupvalidationbot.diligence.DealScreen.Group;
import com.startupvalidationbot.diligence.DealScreen.Result;

/** Plain, self-contained HTML for the private preview. Everything from stored data is escaped. */
final class DealScreenPage {
    private DealScreenPage() { }

    static String render(DealScreen.Screen screen) {
        var html = new StringBuilder("""
                <!DOCTYPE html>
                <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Startup deal screen (preview)</title>
                <style>
                :root{color-scheme:light dark;--line:#8886;--soft:#8881}
                body{font:16px/1.5 system-ui,sans-serif;max-width:760px;margin:0 auto;padding:24px 16px}
                h1{font-size:1.6rem;margin:0}h2{font-size:1.25rem;margin:2.2rem 0 .3rem}h3{font-size:1.1rem;margin:0}h4{font-size:.95rem;margin:.8rem 0 .1rem}
                p{margin:.4rem 0}ul{margin:0;padding-left:1.2rem}article{border:1px solid var(--line);border-radius:8px;padding:16px;margin:12px 0}
                .notice{background:var(--soft);padding:12px 16px;border-radius:8px;margin:16px 0}
                table{border-collapse:collapse;width:100%;margin:.5rem 0;font-size:.95rem}th,td{text-align:left;padding:5px 8px 5px 0;border-bottom:1px solid var(--line);font-weight:400}
                td{text-align:right;font-variant-numeric:tabular-nums}
                </style></head><body>
                <h1>Startup deal screen</h1>
                """);
        html.append("<p>Preview, ").append(screen.asOf()).append("</p>\n")
                .append("<p class=\"notice\">Research, not advice. This sorts deals by basic money checks from their SEC filings. ")
                .append("It cannot tell you which ones will make money. Unknown never counts as good. ")
                .append("If a company files a loss without its minus sign, it can show here as a profit.</p>\n");
        for (Group group : Group.values()) group(html, group, screen.deals().stream().filter(d -> d.group() == group).toList());

        html.append("<h2>What the bot doesn't know</h2>\n<p>Out of ").append(count(screen.deals().size(), "deal"))
                .append(" listed above, how many have no usable figure for each fact. Figures that are too old count as missing.</p>\n<table>");
        screen.missing().forEach((fact, missing) -> html.append("<tr><th scope=\"row\">").append(htmlEscape(fact.label()))
                .append(DealScreen.NOT_COLLECTED.contains(fact) ? " (not read in this preview)" : "")
                .append("</th><td>").append(missing).append("</td></tr>"));
        return html.append("</table>\n<p>Left out: ").append(screen.closedLeftOut()).append(" closed, ")
                .append(screen.otherIndustriesLeftOut()).append(" outside your industries, ")
                .append(screen.wrongCompanyLeftOut()).append(" matched to the wrong company.</p>\n</body></html>\n").toString();
    }

    private static void group(StringBuilder html, Group group, List<Deal> deals) {
        html.append("<h2>").append(group.label()).append(" (").append(deals.size()).append(")</h2>\n<p>").append(switch (group) {
            case FEWEST_WARNING_SIGNS -> "At least 4 of 5 checks clear, including recent cash and the accountant's report. "
                    + "The bot can't read those two yet, so no deal can be here.";
            case HAS_WARNING_SIGNS -> "At least 3 checks known, including at least one warning. Sorted by how many are clear. Deals with the same number are tied and listed by name.";
            case NOT_ENOUGH_INFORMATION -> "Fewer than 3 checks known. Listed by name, not ranked.";
        }).append("</p>\n");
        deals.forEach(deal -> deal(html, deal));
    }

    private static void deal(StringBuilder html, Deal deal) {
        html.append("<article><h3>").append(escape(deal.companyName())).append("</h3>\n<p>").append(escape(deal.reason())).append("</p>\n");
        html.append("<h4>Facts</h4>\n<table>");
        for (Fact fact : Fact.values()) {
            if (DealScreen.NOT_COLLECTED.contains(fact)) continue;
            BigDecimal value = deal.facts().get(fact);
            html.append("<tr><th scope=\"row\">").append(fact.label()).append("</th><td>")
                    .append(value == null ? "Unknown" : DealScreen.money(value)).append("</td></tr>");
        }
        html.append("</table>\n<p>").append(escape(deal.figuresDate()))
                .append(deal.deadline() == null ? " Deadline unknown." : " Stated deadline " + deal.deadline() + ".");
        if (deal.secFilingUrl() != null && deal.secFilingUrl().startsWith("https://www.sec.gov/"))
            html.append(" <a rel=\"noreferrer\" href=\"").append(escape(deal.secFilingUrl())).append("\">SEC filing</a>");
        html.append("</p>\n");
        list(html, "Strengths", explanations(deal, Result.CLEAR), "None found in the known facts.");
        list(html, "Risks to weigh", explanations(deal, Result.WARNING), "None found in the known facts. Read the unknowns below.");
        var unknowns = new java.util.ArrayList<>(explanations(deal, Result.UNKNOWN));
        unknowns.addAll(deal.notes());
        unknowns.add("Price compared with revenue, whether the accounts were audited, and whether the deal is still open are unknown here.");
        list(html, "Not known", unknowns, "");
        html.append("</article>\n");
    }

    private static List<String> explanations(Deal deal, Result result) {
        return deal.checks(result).stream().map(DealScreen.Check::explanation).toList();
    }

    private static void list(StringBuilder html, String title, List<String> items, String empty) {
        html.append("<h4>").append(title).append("</h4>\n");
        if (items.isEmpty()) { html.append("<p>").append(empty).append("</p>\n"); return; }
        html.append("<ul>");
        items.forEach(item -> html.append("<li>").append(escape(item)).append("</li>"));
        html.append("</ul>\n");
    }

    private static String count(int number, String noun) { return number + " " + noun + (number == 1 ? "" : "s"); }
    private static String escape(String value) { return value == null ? "Unknown" : htmlEscape(value); }
}
