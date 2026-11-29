package com.termux.shared.termux.extrakeys;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.Collectors;

public class ExtraKeyButton {

    /** The key name for the name of the extra key if using a dict to define the extra key. {key: name, ...} */
    public static final String KEY_KEY_NAME = "key";

    /** The key name for the macro value of the extra key if using a dict to define the extra key. {macro: value, ...} */
    public static final String KEY_MACRO = "macro";

    /** The key name for the alternate display name of the extra key if using a dict to define the extra key. {display: name, ...} */
    public static final String KEY_DISPLAY_NAME = "display";

    /** The key name for the nested dict to define popup extra key info if using a dict to define the extra key. {popup: {key: name, ...}, ...} */
    public static final String KEY_POPUP = "popup";


    /**
     * The key that will be sent to the terminal, either a control character, like defined in
     * {@link ExtraKeysConstants#PRIMARY_KEY_CODES_FOR_STRINGS} (LEFT, RIGHT, PGUP...) or some text.
     */
    private final String key;

    /**
     * If the key is a macro, i.e. a sequence of keys separated by space.
     */
    private final boolean macro;

    /**
     * The text that will be displayed on the button.
     */
    private final String display;

    /**
     * Directional swipe buttons indexed by {@link ExtraKeyDirection#ordinal()}.
     * {@link ExtraKeyDirection#UP} corresponds to the legacy {@code popup} action.
     */
    private final ExtraKeyButton[] swipeKeys;

    private final boolean hasAnySwipeKey;
    private final boolean hasDiagonalSwipeKeys;


    /**
     * Initialize a {@link ExtraKeyButton}.
     *
     * @param config The {@link JSONObject} containing the info to create the {@link ExtraKeyButton}.
     * @param extraKeyDisplayMap The {@link ExtraKeysConstants.ExtraKeyDisplayMap} that defines the
     *                           display text mapping for the keys if a custom value is not defined
     *                           by {@link #KEY_DISPLAY_NAME}.
     * @param extraKeyAliasMap The {@link ExtraKeysConstants.ExtraKeyDisplayMap} that defines the
     *                           aliases for the actual key names.
     */
    public ExtraKeyButton(@NonNull JSONObject config,
                          @NonNull ExtraKeysConstants.ExtraKeyDisplayMap extraKeyDisplayMap,
                          @NonNull ExtraKeysConstants.ExtraKeyDisplayMap extraKeyAliasMap) throws JSONException {
        this(config, (Map<ExtraKeyDirection, ExtraKeyButton>) null, extraKeyDisplayMap, extraKeyAliasMap);
    }

    /**
     * Initialize a {@link ExtraKeyButton} with a single swipe-up popup button.
     *
     * @param config The {@link JSONObject} containing the info to create the {@link ExtraKeyButton}.
     * @param popup The {@link ExtraKeyButton} optional swipe-up popup button.
     * @param extraKeyDisplayMap The {@link ExtraKeysConstants.ExtraKeyDisplayMap} that defines the
     *                           display text mapping for the keys if a custom value is not defined
     *                           by {@link #KEY_DISPLAY_NAME}.
     * @param extraKeyAliasMap The {@link ExtraKeysConstants.ExtraKeyDisplayMap} that defines the
     *                           aliases for the actual key names.
     */
    public ExtraKeyButton(@NonNull JSONObject config, @Nullable ExtraKeyButton popup,
                          @NonNull ExtraKeysConstants.ExtraKeyDisplayMap extraKeyDisplayMap,
                          @NonNull ExtraKeysConstants.ExtraKeyDisplayMap extraKeyAliasMap) throws JSONException {
        this(config, popup == null ? null : Collections.singletonMap(ExtraKeyDirection.UP, popup),
            extraKeyDisplayMap, extraKeyAliasMap);
    }

    /**
     * Initialize a {@link ExtraKeyButton} with optional directional swipe buttons.
     *
     * @param config The {@link JSONObject} containing the info to create the {@link ExtraKeyButton}.
     * @param swipeKeyMap Optional map of {@link ExtraKeyDirection} to secondary {@link ExtraKeyButton}.
     * @param extraKeyDisplayMap The {@link ExtraKeysConstants.ExtraKeyDisplayMap} that defines the
     *                           display text mapping for the keys if a custom value is not defined
     *                           by {@link #KEY_DISPLAY_NAME}.
     * @param extraKeyAliasMap The {@link ExtraKeysConstants.ExtraKeyDisplayMap} that defines the
     *                           aliases for the actual key names.
     */
    public ExtraKeyButton(@NonNull JSONObject config,
                          @Nullable Map<ExtraKeyDirection, ExtraKeyButton> swipeKeyMap,
                          @NonNull ExtraKeysConstants.ExtraKeyDisplayMap extraKeyDisplayMap,
                          @NonNull ExtraKeysConstants.ExtraKeyDisplayMap extraKeyAliasMap) throws JSONException {
        String keyFromConfig = getStringFromJson(config, KEY_KEY_NAME);
        String macroFromConfig = getStringFromJson(config, KEY_MACRO);
        String[] keys;
        if (keyFromConfig != null && macroFromConfig != null) {
            throw new JSONException("Both key and macro can't be set for the same key. key: \"" + keyFromConfig + "\", macro: \"" + macroFromConfig + "\"");
        } else if (keyFromConfig != null) {
            keys = new String[]{keyFromConfig};
            this.macro = false;
        } else if (macroFromConfig != null) {
            String trimmedMacro = macroFromConfig.trim();
            if (trimmedMacro.isEmpty()) {
                throw new JSONException("Macro must not be empty");
            }
            keys = trimmedMacro.split("\\s+");
            this.macro = true;
        } else {
            throw new JSONException("All keys have to specify either key or macro");
        }

        for (int i = 0; i < keys.length; i++) {
            keys[i] = replaceAlias(extraKeyAliasMap, keys[i]);
        }

        this.key = String.join(" ", keys);

        String displayFromConfig = getStringFromJson(config, KEY_DISPLAY_NAME);
        if (displayFromConfig != null) {
            this.display = displayFromConfig;
        } else {
            this.display = Arrays.stream(keys)
                .map(key -> extraKeyDisplayMap.get(key, key))
                .collect(Collectors.joining(" "));
        }

        ExtraKeyButton[] slots = new ExtraKeyButton[ExtraKeyDirection.values().length];
        boolean anySwipe = false;
        boolean diagonalSwipe = false;
        if (swipeKeyMap != null) {
            for (Map.Entry<ExtraKeyDirection, ExtraKeyButton> entry : swipeKeyMap.entrySet()) {
                ExtraKeyDirection dir = entry.getKey();
                ExtraKeyButton btn = entry.getValue();
                if (dir != null && btn != null) {
                    slots[dir.ordinal()] = btn;
                    anySwipe = true;
                    if (dir.isDiagonal()) {
                        diagonalSwipe = true;
                    }
                }
            }
        }
        this.swipeKeys = slots;
        this.hasAnySwipeKey = anySwipe;
        this.hasDiagonalSwipeKeys = diagonalSwipe;
    }

    public String getStringFromJson(@NonNull JSONObject config, @NonNull String key) {
        try {
            return config.getString(key);
        } catch (JSONException e) {
            return null;
        }
    }

    /** Get {@link #key}. */
    public String getKey() {
        return key;
    }

    /** Check whether a {@link #macro} is defined or not. */
    public boolean isMacro() {
        return macro;
    }

    /** Get {@link #display}. */
    public String getDisplay() {
        return display;
    }

    /** Get the legacy swipe-up popup button ({@link ExtraKeyDirection#UP}). */
    @Nullable
    public ExtraKeyButton getPopup() {
        return getSwipeKey(ExtraKeyDirection.UP);
    }

    /** Get the secondary button bound to {@code direction}, or {@code null} if unassigned. */
    @Nullable
    public ExtraKeyButton getSwipeKey(@NonNull ExtraKeyDirection direction) {
        return swipeKeys[direction.ordinal()];
    }

    /** Return an immutable map of all assigned directional swipe buttons. */
    @NonNull
    public Map<ExtraKeyDirection, ExtraKeyButton> getSwipeKeys() {
        if (!hasAnySwipeKey) {
            return Collections.emptyMap();
        }
        EnumMap<ExtraKeyDirection, ExtraKeyButton> map = new EnumMap<>(ExtraKeyDirection.class);
        for (ExtraKeyDirection dir : ExtraKeyDirection.values()) {
            ExtraKeyButton btn = swipeKeys[dir.ordinal()];
            if (btn != null) {
                map.put(dir, btn);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /** Whether at least one swipe direction is bound on this button. */
    public boolean hasAnySwipeKey() {
        return hasAnySwipeKey;
    }

    /** Whether any diagonal corner swipe ({@code nw}, {@code ne}, {@code sw}, {@code se}) is bound. */
    public boolean hasDiagonalSwipeKeys() {
        return hasDiagonalSwipeKeys;
    }

    /**
     * Replace the alias with its actual key name if found in extraKeyAliasMap.
     */
    public static String replaceAlias(@NonNull ExtraKeysConstants.ExtraKeyDisplayMap extraKeyAliasMap, String key) {
        return extraKeyAliasMap.get(key, key);
    }

}
