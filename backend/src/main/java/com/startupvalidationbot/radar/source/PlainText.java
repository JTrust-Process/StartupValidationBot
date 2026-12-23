package com.startupvalidationbot.radar.source;

import java.text.Normalizer;
import java.util.regex.Pattern;

/** Makes text written by strangers safe to show in email: no links and no hidden characters. */
public final class PlainText {
    private static final int MAX_LENGTH = 4000;
    /** Zero-width, right-to-left and blank-looking characters, which can disguise an address. */
    private static final Pattern HIDDEN = Pattern.compile(
            "[\\p{Cf}\\p{Co}\\u034f\\u115f\\u1160\\u180b-\\u180f\\u2800\\u3164\\ufe00-\\ufe0f]");
    private static final Pattern BREAKS = Pattern.compile("[\\p{Cc}\\p{Z}]+");
    private static final String LABEL = "[\\p{L}\\p{N}_-]";
    private static final String DOMAIN = "(?<!" + LABEL + ")" + LABEL + "++(?:\\." + LABEL + "++)*\\.\\p{L}" + LABEL + "++";
    /** Anything with a scheme, an @ inside a word, a domain followed by a port or path, or an IP address. */
    private static final Pattern ADDRESS = Pattern.compile("(?i)(?<![\\p{L}\\p{N}])[a-z][a-z0-9+.-]{1,20}://\\S*"
            + "|(?<![\\p{L}\\p{N}])(?:mailto|tel|sms):\\S*"
            + "|(?<!\\S)[^\\s@]++@\\S+"
            + "|" + DOMAIN + "\\.?[/:?#]\\S*"
            + "|(?<![\\p{N}.])(?:\\p{Nd}{1,3}\\.){3}\\p{Nd}{1,3}(?![\\p{N}.])\\S*"
            + "|(?<!\\S)www\\.\\S*");
    /** Mail apps also turn "acme.com" into a link; "acme com" stays readable and is not one. */
    private static final Pattern BARE_DOMAIN = Pattern.compile(DOMAIN);
    private static final Pattern PHONE = Pattern.compile("(?<![\\p{L}\\p{N}])\\+?(?:\\p{Nd}[ ().-]{0,3}+){10,15}(?!\\p{Nd})");

    private PlainText() { }

    public static String withoutLinks(String value) {
        if (value == null) return "";
        String text = value.length() > MAX_LENGTH ? value.substring(0, MAX_LENGTH) : value;
        text = HIDDEN.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("");
        text = BREAKS.matcher(text.replace("\u3002", ". ")).replaceAll(" ");
        text = ADDRESS.matcher(text).replaceAll(" ");
        text = PHONE.matcher(text).replaceAll(" ");
        text = BARE_DOMAIN.matcher(text).replaceAll(match -> match.group().replace('.', ' '));
        return text.replaceAll(" {2,}", " ").trim();
    }
}
