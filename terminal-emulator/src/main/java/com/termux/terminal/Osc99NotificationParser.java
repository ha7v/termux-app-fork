package com.termux.terminal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded, Android-free parser for kitty's OSC 99 text notifications.
 * @see <a href="https://sw.kovidgoyal.net/kitty/desktop-notifications/">Protocol specification</a>
 */
final class Osc99NotificationParser {
    private static final int MAX_PENDING = 32;
    private static final int MAX_BYTES = 16 * 1024;
    private static final int MAX_TOTAL_BYTES = 64 * 1024;
    private final TerminalOutput mOutput;
    private final LinkedHashMap<String, Pending> mPending = new LinkedHashMap<>();
    private int mBytes;

    Osc99NotificationParser(TerminalOutput output) {
        mOutput = output;
    }

    void reset() {
        mPending.clear();
        mBytes = 0;
    }

    void handle(String text) {
        int separator = text.indexOf(';');
        if (separator < 0) return;
        String id = null;
        String type = "title";
        boolean done = true, encoded = false;
        String actions = null, occasion = null, sound = null;
        for (String pair : text.substring(0, separator).split(":")) {
            if (pair.length() < 2 || pair.charAt(1) != '=') continue;
            String value = pair.substring(2);
            switch (pair.charAt(0)) {
                case 'i':
                    if (!validId(value)) return;
                    id = value;
                    break;
                case 'p': type = value; break;
                case 'd': done = !"0".equals(value); break;
                case 'e': encoded = "1".equals(value); break;
                case 'a': actions = value; break;
                case 'o': occasion = value; break;
                case 's': sound = value; break;
                default: break;
            }
        }
        String payload = text.substring(separator + 1);
        if ("?".equals(type)) {
            if (payload.isEmpty()) mOutput.writeRaw("\033]99;i=" + (id == null ? "0" : id)
                + ":p=?;p=title,body,close:a=focus,report:o=always,unfocused,invisible:s=system,silent\033\\");
            return;
        }
        if ("close".equals(type)) {
            if (id != null && payload.isEmpty()) {
                remove(id);
                mOutput.onNotificationClosed(id);
            }
            return;
        }
        if (!"title".equals(type) && !"body".equals(type)) return;

        // Empty string is reserved internally for anonymous chunks, not a protocol identifier.
        String key = id == null ? "" : id;
        Pending pending = mPending.get(key);
        if (pending == null) {
            if (mPending.size() == MAX_PENDING) removeOldest();
            pending = new Pending();
            mPending.put(key, pending);
        }
        int previousBytes = pending.size();
        if (!pending.discarded) {
            if (actions != null) pending.actions(actions);
            if (occasion != null) {
                switch (occasion) {
                    case "always": pending.occasion = TerminalNotification.Occasion.ALWAYS; break;
                    case "unfocused": pending.occasion = TerminalNotification.Occasion.UNFOCUSED; break;
                    case "invisible": pending.occasion = TerminalNotification.Occasion.INVISIBLE; break;
                    default: break;
                }
            }
            if (sound != null) {
                Text decoded = new Text();
                if (decoded.append(sound, true) && decoded.complete()) {
                    String name = decoded.value();
                    if ("silent".equals(name)) pending.silent = true;
                    else if ("system".equals(name)) pending.silent = false;
                }
            }
            Text field = "title".equals(type) ? pending.title : pending.body;
            if (!field.append(payload, encoded) || pending.size() > MAX_BYTES) pending.discard();
        }
        mBytes += pending.size() - previousBytes;
        // Keep a bounded tombstone for an over-limit message, so its final tail is not displayed.
        while (mBytes > MAX_TOTAL_BYTES) {
            for (Pending oldest : mPending.values()) {
                if (oldest.size() == 0) continue;
                mBytes -= oldest.size();
                oldest.discard();
                break;
            }
        }
        if (!done) return;
        remove(key);
        if (pending.discarded || !pending.title.complete() || !pending.body.complete()) return;
        String title = pending.title.value();
        String body = pending.body.value();
        if (title.isEmpty()) {
            title = body;
            body = "";
        }
        if (!title.isEmpty()) mOutput.onNotification(new TerminalNotification(id, title,
            body.isEmpty() ? null : body, pending.occasion, pending.silent, pending.focus, pending.report));
    }

    private static boolean validId(String id) {
        if (id.isEmpty() || id.length() > 128) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '+' || c == '.')) return false;
        }
        return true;
    }

    private void remove(String key) {
        Pending old = mPending.remove(key);
        if (old != null) mBytes -= old.size();
    }

    private void removeOldest() {
        Iterator<Map.Entry<String, Pending>> iterator = mPending.entrySet().iterator();
        if (iterator.hasNext()) {
            mBytes -= iterator.next().getValue().size();
            iterator.remove();
        }
    }

    private static final class Pending {
        Text title = new Text(), body = new Text();
        boolean discarded, silent, report;
        boolean focus = true;
        TerminalNotification.Occasion occasion = TerminalNotification.Occasion.ALWAYS;

        int size() { return title.size() + body.size(); }
        void discard() {
            discarded = true;
            title = new Text();
            body = new Text();
        }
        void actions(String value) {
            for (String action : value.split(",")) {
                switch (action) {
                    case "focus": focus = true; break;
                    case "-focus": focus = false; break;
                    case "report": report = true; break;
                    case "-report": report = false; break;
                    default: break;
                }
            }
        }
    }

    /** Bytes and Base64 residue survive chunks; UTF-8 is decoded only after the field is complete. */
    private static final class Text {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int residue, bits;

        int size() { return bytes.size(); }
        boolean complete() { return bits != 6 && residue == 0; }
        boolean append(String value, boolean encoded) {
            if (!encoded) {
                if (!complete()) return false;
                bits = residue = 0;
                byte[] raw = value.getBytes(StandardCharsets.UTF_8);
                if (bytes.size() + raw.length > MAX_BYTES) return false;
                bytes.write(raw, 0, raw.length);
                return true;
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '=') {
                    if (!complete()) return false;
                    bits = residue = 0;
                    continue;
                }
                int digit;
                if (c >= 'A' && c <= 'Z') digit = c - 'A';
                else if (c >= 'a' && c <= 'z') digit = c - 'a' + 26;
                else if (c >= '0' && c <= '9') digit = c - '0' + 52;
                else if (c == '+') digit = 62;
                else if (c == '/') digit = 63;
                else return false;
                residue = (residue << 6) | digit;
                bits += 6;
                if (bits >= 8) {
                    bits -= 8;
                    if (bytes.size() == MAX_BYTES) return false;
                    bytes.write(residue >> bits);
                    residue &= (1 << bits) - 1;
                }
            }
            return true;
        }
        String value() {
            String raw = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            StringBuilder clean = new StringBuilder(raw.length());
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if ((c >= 32 && (c < 127 || c > 159)) || c == '\n' || c == '\t') clean.append(c);
            }
            return clean.toString().trim();
        }
    }
}
