package com.termux.terminal;

import androidx.annotation.Nullable;

/** A complete OSC 99 notification. Android presentation and session identity belong to the host. */
public final class TerminalNotification {
    public enum Occasion { ALWAYS, UNFOCUSED, INVISIBLE }

    @Nullable private final String mId;
    private final String mTitle;
    @Nullable private final String mBody;
    private final Occasion mOccasion;
    private final boolean mSilent;
    private final boolean mFocusOnActivate;
    private final boolean mReportOnActivate;

    TerminalNotification(@Nullable String id, String title, @Nullable String body, Occasion occasion,
                         boolean silent, boolean focusOnActivate, boolean reportOnActivate) {
        mId = id;
        mTitle = title;
        mBody = body;
        mOccasion = occasion;
        mSilent = silent;
        mFocusOnActivate = focusOnActivate;
        mReportOnActivate = reportOnActivate;
    }

    /** Null means anonymous: every completed notification must create a separate card. */
    @Nullable public String getId() { return mId; }
    public String getTitle() { return mTitle; }
    @Nullable public String getBody() { return mBody; }
    public Occasion getOccasion() { return mOccasion; }
    public boolean isSilent() { return mSilent; }
    public boolean isFocusOnActivate() { return mFocusOnActivate; }
    public boolean isReportOnActivate() { return mReportOnActivate; }

    /** Only parser-validated identifiers can enter this object. Anonymous replies use i=0. */
    public String getActivationReport() {
        return "\033]99;i=" + (mId == null ? "0" : mId) + ";\033\\";
    }
}
