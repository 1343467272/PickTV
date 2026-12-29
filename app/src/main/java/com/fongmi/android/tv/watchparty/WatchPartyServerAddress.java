package com.fongmi.android.tv.watchparty;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Locale;

import okhttp3.HttpUrl;

/**
 * Validates and normalizes the Watch Party server address typed by the user.
 *
 * <p>Input is forgiving: a missing scheme is inferred ({@code http} for trusted
 * LAN hosts, {@code https} otherwise), trailing slashes and invisible
 * characters are stripped, and internationalized hosts are converted to ASCII.
 * Public hosts are still required to use HTTPS.</p>
 */
final class WatchPartyServerAddress {

    private WatchPartyServerAddress() {
    }

    static boolean isValid(String value) {
        return !normalize(value).isEmpty();
    }

    /** Returns the canonical address, or "" when it cannot be accepted. */
    static String normalize(String value) {
        String text = clean(value);
        if (text.isEmpty()) return "";
        if (!hasScheme(text)) text = inferScheme(hostPart(text)) + text;
        HttpUrl url = HttpUrl.parse(text);
        if (url == null) return "";
        if (!url.username().isEmpty() || !url.password().isEmpty()) return "";
        String scheme = url.scheme();
        String host = url.host();
        boolean secure = "https".equalsIgnoreCase(scheme);
        boolean trustedPlain = "http".equalsIgnoreCase(scheme) && (isPrivateLiteral(host) || isPrivateHostname(host));
        if (!secure && !trustedPlain) return "";
        return url.toString().replaceAll("/+$", "");
    }

    /** Removes BOM / zero-width / non-breaking characters commonly pasted in. */
    private static String clean(String value) {
        if (value == null) return "";
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\uFEFF' || c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\u00A0') continue;
            builder.append(c);
        }
        return builder.toString().trim();
    }

    private static boolean hasScheme(String text) {
        int end = text.indexOf("://");
        if (end <= 0) return false;
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            boolean first = i == 0;
            if (first ? !Character.isLetter(c) : !(Character.isLetterOrDigit(c) || c == '+' || c == '-' || c == '.')) return false;
        }
        return true;
    }

    private static String inferScheme(String host) {
        return isPrivateLiteral(host) || isPrivateHostname(host) ? "http://" : "https://";
    }

    private static String hostPart(String text) {
        int end = text.length();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '/' || c == '?' || c == '#') { end = i; break; }
        }
        String rest = text.substring(0, end);
        int at = rest.lastIndexOf('@');
        if (at >= 0) rest = rest.substring(at + 1);
        if (rest.startsWith("[")) {
            int close = rest.indexOf(']');
            return close > 0 ? rest.substring(0, close + 1) : rest;
        }
        int colon = rest.lastIndexOf(':');
        return colon >= 0 ? rest.substring(0, colon) : rest;
    }

    /** Single-label and mDNS style names are treated as trusted LAN hosts. */
    private static boolean isPrivateHostname(String host) {
        String name = stripBrackets(host).toLowerCase(Locale.ROOT);
        if (name.isEmpty() || name.equals("localhost")) return false;
        if (!name.contains(".")) return true;
        return name.endsWith(".local") || name.endsWith(".lan") || name.endsWith(".home") || name.endsWith(".internal") || name.endsWith(".localdomain");
    }

    private static boolean isPrivateLiteral(String host) {
        String literal = stripBrackets(host);
        if (!isIpv4Literal(literal) && !literal.contains(":")) return false;
        try {
            InetAddress address = InetAddress.getByName(literal);
            if (address.isAnyLocalAddress()) return false;
            if (address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress()) return true;
            if (!(address instanceof Inet6Address)) return false;
            byte[] bytes = address.getAddress();
            return (bytes[0] & 0xfe) == 0xfc;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String stripBrackets(String host) {
        return host != null && host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    private static boolean isIpv4Literal(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (int i = 0; i < part.length(); i++) if (!Character.isDigit(part.charAt(i))) return false;
            try {
                if (Integer.parseInt(part) > 255) return false;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return true;
    }
}
