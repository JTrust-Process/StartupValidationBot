package com.startupvalidationbot.radar.source;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads untrusted HTML in one forward pass, so the cost grows only with the page's length.
 * Regular expressions on whole pages can overflow the stack or run for hours on hostile input.
 * Reading stops at the first tag or comment that never ends.
 */
public final class HtmlScanner {
    private static final Set<String> SKIPPED = Set.of("script", "style", "textarea", "template");
    private static final int MAX_ATTRIBUTES = 50;
    private static final int MAX_NAME_LENGTH = 50;

    public interface Visitor {
        void open(String name, Map<String, String> attributes);

        default void close(String name) { }

        default void text(String text) { }
    }

    private final String html;
    private int position;

    private HtmlScanner(String html) {
        this.html = html;
    }

    public static void scan(String html, Visitor visitor) {
        if (html != null) new HtmlScanner(html).run(visitor);
    }

    private void run(Visitor visitor) {
        int textStart = 0;
        while (true) {
            int tag = html.indexOf('<', position);
            if (tag < 0 || tag + 1 >= html.length()) break;
            char next = html.charAt(tag + 1);
            if (!Character.isLetter(next) && next != '/' && next != '!' && next != '?') {
                position = tag + 1;
                continue;
            }
            if (tag > textStart) visitor.text(html.substring(textStart, tag));
            position = tag + 1;
            if (!markup(next, visitor)) return;
            textStart = position;
        }
        if (textStart < html.length()) visitor.text(html.substring(textStart));
    }

    /** Consumes one tag or comment. Returns false when it never ends. */
    private boolean markup(char first, Visitor visitor) {
        if (html.startsWith("!--", position)) return skipPast("-->", position + 1);
        if (first == '!' || first == '?') return skipPast(">", position);
        boolean closing = first == '/';
        if (closing) position++;
        String name = name(word("/>"));
        Map<String, String> attributes = new HashMap<>();
        if (!attributes(attributes)) return false;
        if (closing) {
            visitor.close(name);
            return true;
        }
        visitor.open(name, attributes);
        return !SKIPPED.contains(name) || skipElement(name);
    }

    private boolean attributes(Map<String, String> attributes) {
        while (true) {
            while (position < html.length() && (isSpace() || html.charAt(position) == '/')) position++;
            if (position >= html.length()) return false;
            if (html.charAt(position) == '>') {
                position++;
                return true;
            }
            int start = position++;
            word("/>=");
            String name = name(html.substring(start, position));
            while (position < html.length() && isSpace()) position++;
            String value = "";
            if (position < html.length() && html.charAt(position) == '=') {
                position++;
                while (position < html.length() && isSpace()) position++;
                if (position >= html.length()) return false;
                char quote = html.charAt(position);
                if (quote == '"' || quote == '\'') {
                    int end = html.indexOf(quote, position + 1);
                    if (end < 0) return false;
                    value = html.substring(position + 1, end);
                    position = end + 1;
                } else {
                    value = word(">");
                }
            }
            if (attributes.size() < MAX_ATTRIBUTES) attributes.putIfAbsent(name, value);
        }
    }

    /** No real name is this long, and Java lowercases some long text very slowly. */
    private static String name(String word) {
        return word.length() > MAX_NAME_LENGTH ? "" : word.toLowerCase(Locale.ROOT);
    }

    private boolean skipElement(String name) {
        for (int end = html.indexOf("</", position); end >= 0; end = html.indexOf("</", end + 2)) {
            if (html.regionMatches(true, end + 2, name, 0, name.length())) return skipPast(">", end);
        }
        return false;
    }

    private boolean skipPast(String terminator, int from) {
        int end = html.indexOf(terminator, from);
        position = end + terminator.length();
        return end >= 0;
    }

    /** Reads up to white space or one of the stop characters. */
    private String word(String stops) {
        int start = position;
        while (position < html.length() && !isSpace() && stops.indexOf(html.charAt(position)) < 0) position++;
        return html.substring(start, position);
    }

    private boolean isSpace() {
        return Character.isWhitespace(html.charAt(position));
    }
}
