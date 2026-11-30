package com.termux.terminal;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bounded, deduplicated hyperlink table for {@code OSC 8} native terminal hyperlinks.
 * <p>
 * Valid URIs are assigned monotonically increasing {@code int} IDs stored lazily in
 * {@link TerminalRow#mHyperlinkIds} only on rows that actually contain hyperlinks, keeping memory
 * overhead at zero on plain rows. Because IDs are never reused across evictions, evicting the
 * oldest entry when the table is full is {@code O(1)} and does not require scanning or clearing
 * transcript rows (stale cell IDs simply resolve to {@code null}). Unsafe schemes (such as
 * {@code javascript:}, {@code intent:}, {@code content:}, and {@code data:}) are rejected at
 * ingestion.
 */
public final class HyperlinkTable {

    /** Maximum number of distinct live hyperlinks per {@link TerminalBuffer}. */
    public static final int MAX_HYPERLINKS = 1024;
    /** Maximum accepted URI length in UTF-16 code units. */
    public static final int MAX_URI_LENGTH = 2048;

    /** Insertion/recency-ordered map from monotonic ID to URI; reads do not mutate iteration order. */
    private final LinkedHashMap<Integer, String> mIdToUri = new LinkedHashMap<>(64, 0.75f, false);
    private final HashMap<String, Integer> mUriToId = new HashMap<>();
    private int mNextId = 1;

    /** Whether the monotonic ID space is exhausted and requires compaction before assigning a new ID. */
    boolean isIdSpaceExhausted() {
        return mNextId == Integer.MAX_VALUE;
    }

    /**
     * Validate and register an {@code OSC 8} URI in {@code O(1)} time, returning its positive
     * monotonic {@code int} ID, or {@code 0} if empty/unsafe/invalid.
     *
     * <p>If the URI is already present, its existing ID is returned and refreshed to most-recent
     * position. If the table is at capacity, the oldest entry other than {@code protectedId} is
     * evicted in {@code O(1)} without scanning rows.
     */
    public int register(String rawUri, int protectedId) {
        if (!isSafeHyperlinkUri(rawUri)) return 0;

        Integer existing = mUriToId.get(rawUri);
        if (existing != null) {
            // Refresh recency order on write while keeping getUri() strictly read-only.
            mIdToUri.remove(existing);
            mIdToUri.put(existing, rawUri);
            return existing;
        }

        if (mNextId == Integer.MAX_VALUE) {
            return -1;
        }

        if (mIdToUri.size() >= MAX_HYPERLINKS) {
            evictOldest(protectedId);
        }

        int id = mNextId++;
        mIdToUri.put(id, rawUri);
        mUriToId.put(rawUri, id);
        return id;
    }

    private void evictOldest(int protectedId) {
        Iterator<Map.Entry<Integer, String>> it = mIdToUri.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, String> entry = it.next();
            if (entry.getKey() != protectedId) {
                it.remove();
                mUriToId.remove(entry.getValue());
                return;
            }
        }
    }

    public String getUri(int id) {
        if (id <= 0) return null;
        return mIdToUri.get(id);
    }

    public boolean isEmpty() {
        return mIdToUri.isEmpty();
    }

    public int size() {
        return mIdToUri.size();
    }

    public void clear() {
        mIdToUri.clear();
        mUriToId.clear();
    }

    /** Sweep any hyperlink IDs not in {@code referencedIds} and not equal to {@code protectedId}. */
    public void retainOnly(Set<Integer> referencedIds, int protectedId) {
        if (mIdToUri.isEmpty()) return;
        Iterator<Map.Entry<Integer, String>> it = mIdToUri.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, String> entry = it.next();
            int id = entry.getKey();
            if (id != protectedId && !referencedIds.contains(id)) {
                it.remove();
                mUriToId.remove(entry.getValue());
            }
        }
    }

    /**
     * Reassign compact contiguous IDs {@code 1..N} for all live entries, returning the mapping from
     * old ID to new ID so the owning {@link TerminalBuffer} can rewrite live cells on rare 31-bit
     * ID exhaustion.
     */
    HashMap<Integer, Integer> compactIds() {
        HashMap<Integer, Integer> remap = new HashMap<>(mIdToUri.size());
        LinkedHashMap<Integer, String> rebuilt = new LinkedHashMap<>(mIdToUri.size());
        mUriToId.clear();
        int next = 1;
        for (Map.Entry<Integer, String> entry : mIdToUri.entrySet()) {
            int newId = next++;
            String uri = entry.getValue();
            remap.put(entry.getKey(), newId);
            rebuilt.put(newId, uri);
            mUriToId.put(uri, newId);
        }
        mIdToUri.clear();
        mIdToUri.putAll(rebuilt);
        mNextId = next;
        return remap;
    }

    /** Append URIs referenced on {@code row} in left-to-right order. */
    public void collectRowHyperlinks(TerminalRow row, LinkedHashSet<CharSequence> out) {
        if (row == null || row.mHyperlinkIds == null || mIdToUri.isEmpty()) return;
        int prevId = 0;
        for (int col = 0; col < row.mHyperlinkIds.length; col++) {
            int id = row.mHyperlinkIds[col];
            if (id > 0 && id != prevId) {
                String uri = getUri(id);
                if (uri != null) out.add(uri);
            }
            prevId = id;
        }
    }

    /**
     * Validate an {@code OSC 8} URI per the OSC 8 Hyperlinks in Terminal Emulators specification.
     *
     * <p>Allows navigable schemes ({@code http}, {@code https}, {@code ftp}, {@code ftps},
     * {@code mailto}, {@code tel}) and copy-safe schemes commonly emitted over local/SSH sessions
     * ({@code file}, {@code ssh}, {@code sftp}), while rejecting dangerous payloads
     * ({@code javascript:}, {@code intent:}, {@code content:}, {@code data:}) and control chars.
     * External {@code ACTION_VIEW} dispatch enforces its own stricter scheme boundary so
     * {@code file://} URIs are never passed to Android intents.
     */
    public static boolean isSafeHyperlinkUri(String uri) {
        if (uri == null) return false;
        int len = uri.length();
        if (len == 0 || len > MAX_URI_LENGTH) return false;

        for (int i = 0; i < len; i++) {
            char c = uri.charAt(i);
            if (c <= 0x20 || c == 0x7F) return false;
        }

        int colonIdx = uri.indexOf(':');
        if (colonIdx <= 0 || colonIdx > 16) return false;

        String scheme = uri.substring(0, colonIdx).toLowerCase(Locale.US);
        switch (scheme) {
            case "http":
            case "https":
            case "ftp":
            case "ftps":
            case "ssh":
            case "sftp":
                return uri.regionMatches(colonIdx + 1, "//", 0, 2) && len > colonIdx + 3;
            case "file":
                return uri.regionMatches(colonIdx + 1, "//", 0, 2)
                    && hasValidFilePath(uri, colonIdx + 3, len);
            case "mailto":
            case "tel":
                return len > colonIdx + 1;
            default:
                return false;
        }
    }

    /**
     * Check whether {@code text[authorityStart..end)} contains an RFC 8089 / OSC 8 {@code file://}
     * path starting with {@code '/'} before any {@code '?'} query or {@code '#'} fragment.
     */
    public static boolean hasValidFilePath(String text, int authorityStart, int end) {
        int pathEnd = findFilePathEnd(text, authorityStart, end);
        int slashIdx = text.indexOf('/', authorityStart);
        return slashIdx >= authorityStart && slashIdx < pathEnd;
    }

    /**
     * Extract the pure decoded POSIX path from a {@code file://} URI (RFC 8089 / OSC 8), stripping
     * the scheme, optional hostname authority, {@code ?query}, and {@code #fragment}, and
     * percent-decoding UTF-8 bytes without altering literal {@code '+'}.
     */
    public static String extractFilePath(String uri) {
        if (uri == null || !uri.regionMatches(true, 0, "file://", 0, 7)) return null;
        int pathEnd = findFilePathEnd(uri, 7, uri.length());
        int slashIdx = uri.indexOf('/', 7);
        if (slashIdx < 7 || slashIdx >= pathEnd) return null;

        String decoded = percentDecodeUtf8(uri.substring(slashIdx, pathEnd));
        if (decoded == null || decoded.isEmpty() || decoded.indexOf('\0') >= 0) {
            return null;
        }
        return decoded;
    }

    /** Percent-decode RFC 3986 UTF-8 {@code %XX} escapes while preserving literal {@code '+'}. */
    public static String percentDecodeUtf8(String input) {
        if (input == null) return null;
        if (input.indexOf('%') < 0) return input;

        int len = input.length();
        StringBuilder sb = new StringBuilder(len);
        ByteArrayOutputStream utf8Buf = new ByteArrayOutputStream(32);

        int i = 0;
        while (i < len) {
            char c = input.charAt(i);
            if (c == '%' && i + 2 < len) {
                int hi = Character.digit(input.charAt(i + 1), 16);
                int lo = Character.digit(input.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    utf8Buf.write((hi << 4) | lo);
                    i += 3;
                    continue;
                }
            }
            if (utf8Buf.size() > 0) {
                sb.append(new String(utf8Buf.toByteArray(), StandardCharsets.UTF_8));
                utf8Buf.reset();
            }
            sb.append(c);
            i++;
        }
        if (utf8Buf.size() > 0) {
            sb.append(new String(utf8Buf.toByteArray(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    private static int findFilePathEnd(String text, int authorityStart, int end) {
        int pathEnd = end;
        int qIdx = text.indexOf('?', authorityStart);
        int hIdx = text.indexOf('#', authorityStart);
        if (qIdx >= 0 && qIdx < pathEnd) pathEnd = qIdx;
        if (hIdx >= 0 && hIdx < pathEnd) pathEnd = hIdx;
        return pathEnd;
    }
}
