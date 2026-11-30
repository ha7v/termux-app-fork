package com.termux.shared.termux.data;

import androidx.annotation.Nullable;

import com.termux.terminal.HyperlinkTable;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class TermuxUrlUtils {

    public static Pattern URL_MATCH_REGEX;

    public static Pattern getUrlMatchRegex() {
        if (URL_MATCH_REGEX != null) return URL_MATCH_REGEX;

        StringBuilder regex_sb = new StringBuilder();

        regex_sb.append("(");                       // Begin first matching group.
        regex_sb.append("(?:");                     // Begin scheme group.
        regex_sb.append("dav|");                    // The DAV proto.
        regex_sb.append("dict|");                   // The DICT proto.
        regex_sb.append("dns|");                    // The DNS proto.
        regex_sb.append("file|");                   // File path.
        regex_sb.append("finger|");                 // The Finger proto.
        regex_sb.append("ftp(?:s?)|");              // The FTP proto.
        regex_sb.append("git|");                    // The Git proto.
        regex_sb.append("gemini|");                 // The Gemini proto.
        regex_sb.append("gopher|");                 // The Gopher proto.
        regex_sb.append("http(?:s?)|");             // The HTTP proto.
        regex_sb.append("imap(?:s?)|");             // The IMAP proto.
        regex_sb.append("irc(?:[6s]?)|");           // The IRC proto.
        regex_sb.append("ip[fn]s|");                // The IPFS proto.
        regex_sb.append("ldap(?:s?)|");             // The LDAP proto.
        regex_sb.append("pop3(?:s?)|");             // The POP3 proto.
        regex_sb.append("redis(?:s?)|");            // The Redis proto.
        regex_sb.append("rsync|");                  // The Rsync proto.
        regex_sb.append("rtsp(?:[su]?)|");          // The RTSP proto.
        regex_sb.append("sftp|");                   // The SFTP proto.
        regex_sb.append("smb(?:s?)|");              // The SAMBA proto.
        regex_sb.append("smtp(?:s?)|");             // The SMTP proto.
        regex_sb.append("ssh|");                    // The SSH proto.
        regex_sb.append("svn(?:(?:\\+ssh)?)|");     // The Subversion proto.
        regex_sb.append("tcp|");                    // The TCP proto.
        regex_sb.append("telnet|");                 // The Telnet proto.
        regex_sb.append("tftp|");                   // The TFTP proto.
        regex_sb.append("udp|");                    // The UDP proto.
        regex_sb.append("vnc|");                    // The VNC proto.
        regex_sb.append("ws(?:s?)");                // The Websocket proto.
        regex_sb.append(")://");                    // End scheme group.
        regex_sb.append(")");                       // End first matching group.


        // Begin second matching group.
        regex_sb.append("(");

        // User name and/or password in format 'user:pass@'.
        regex_sb.append("(?:\\S+(?::\\S*)?@)?");

        // Begin host group.
        regex_sb.append("(?:");

        // IPv4 address (from http://www.regular-expressions.info/examples.html).
        regex_sb.append("(?:(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)\\.){3}(?:25[0-5]|2[0-4][0-9]|[01]?[0-9][0-9]?)|");

        // IPv6 literal address (RFC 3986 / RFC 6874).
        regex_sb.append("\\[[0-9a-fA-F:.]+(?:%25[a-zA-Z0-9._~-]+)?\\]|");

        // Host name or domain.
        regex_sb.append("(?:(?:[a-z\\u00a1-\\uffff0-9]-*)*[a-z\\u00a1-\\uffff0-9]+)(?:(?:\\.(?:[a-z\\u00a1-\\uffff0-9]-*)*[a-z\\u00a1-\\uffff0-9]+)*(?:\\.(?:[a-z\\u00a1-\\uffff0-9]-*){1,}[a-z\\u00a1-\\uffff0-9]{1,}))?|");

        // Just path. Used in case of 'file:///' scheme (including dotfiles, underscores, and root '/').
        regex_sb.append("/(?:[a-zA-Z0-9:@%\\-._~+]*)");

        // End host group.
        regex_sb.append(")");

        // Port number.
        regex_sb.append("(?::\\d{1,5})?");

        // Resource path with optional query string.
        regex_sb.append("(?:/[a-zA-Z0-9:@%\\-._~!$&()*+,;=?/]*)?");

        // Fragment.
        regex_sb.append("(?:#[a-zA-Z0-9:@%\\-._~!$&()*+,;=?/]*)?");

        // End second matching group.
        regex_sb.append(")");

        URL_MATCH_REGEX = Pattern.compile(
            regex_sb.toString(),
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE | Pattern.DOTALL);

        return URL_MATCH_REGEX;
    }

    public static LinkedHashSet<CharSequence> extractUrls(String text) {
        LinkedHashSet<CharSequence> urlSet = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) return urlSet;
        Matcher matcher = getUrlMatchRegex().matcher(text);

        while (matcher.find()) {
            int matchStart = matcher.start(1);
            int schemeEnd = matcher.end(1);
            int matchEnd = trimTrailingPunctuation(text, matchStart, matcher.end());
            if (!isValidMatchedUrl(text, matchStart, schemeEnd, matchEnd)) continue;
            urlSet.add(text.substring(matchStart, matchEnd));
        }

        return urlSet;
    }

    /**
     * Extract the URL within {@code text} whose span covers {@code offset}, or {@code null} if the
     * character at {@code offset} does not lie inside any matched URL.
     */
    @Nullable
    public static String extractUrlAtOffset(@Nullable String text, int offset) {
        if (text == null || offset < 0 || offset >= text.length()) return null;
        Matcher matcher = getUrlMatchRegex().matcher(text);
        while (matcher.find()) {
            int matchStart = matcher.start(1);
            int schemeEnd = matcher.end(1);
            int matchEnd = trimTrailingPunctuation(text, matchStart, matcher.end());
            if (!isValidMatchedUrl(text, matchStart, schemeEnd, matchEnd)) continue;
            if (offset >= matchStart && offset < matchEnd) {
                return text.substring(matchStart, matchEnd);
            }
        }
        return null;
    }

    public static boolean isFileUrl(@Nullable String url) {
        return url != null && url.regionMatches(true, 0, "file://", 0, 7);
    }

    /**
     * Whether {@code url} may be dispatched externally via Android {@code Intent.ACTION_VIEW}.
     * {@code file://}, {@code content://}, {@code intent://}, {@code javascript:}, and
     * {@code data:} must never be dispatched via {@code ACTION_VIEW}.
     */
    public static boolean isExternalOpenAllowed(@Nullable String url) {
        if (url == null || url.isEmpty()) return false;
        int colonIdx = url.indexOf(':');
        if (colonIdx <= 0) return false;
        String scheme = url.substring(0, colonIdx).toLowerCase(Locale.US);
        switch (scheme) {
            case "file":
            case "content":
            case "intent":
            case "javascript":
            case "data":
                return false;
            default:
                return true;
        }
    }

    /**
     * Extract the pure decoded POSIX path from a {@code file://} URI (RFC 8089 / OSC 8), stripping
     * the scheme, optional hostname authority, {@code ?query}, and {@code #fragment}, and
     * percent-decoding UTF-8 bytes without altering literal {@code '+'}.
     */
    @Nullable
    public static String extractFilePath(@Nullable String url) {
        return HyperlinkTable.extractFilePath(url);
    }

    /**
     * Return the text to copy to the clipboard for {@code url}: pure decoded path for
     * {@code file://} URIs, or the original URL for all other schemes.
     */
    @Nullable
    public static String getClipboardTextForUrl(@Nullable String url) {
        if (url == null) return null;
        String filePath = extractFilePath(url);
        return filePath != null ? filePath : url;
    }

    private static int trimTrailingPunctuation(String text, int start, int end) {
        int openParens = 0;
        int closeParens = 0;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c == '(') openParens++;
            else if (c == ')') closeParens++;
        }
        while (end > start) {
            char last = text.charAt(end - 1);
            if (last == ')') {
                if (closeParens > openParens) {
                    closeParens--;
                    end--;
                    continue;
                }
                break;
            }
            if (last == '.' || last == ',' || last == ';' || last == ':' || last == '!' || last == '?') {
                end--;
                continue;
            }
            break;
        }
        return end;
    }

    private static boolean isValidMatchedUrl(String text, int start, int schemeEnd, int end) {
        if (end <= schemeEnd) return false;
        if (text.regionMatches(true, start, "file://", 0, 7)) {
            return HyperlinkTable.hasValidFilePath(text, schemeEnd, end);
        }
        return text.charAt(schemeEnd) != '/';
    }

}
