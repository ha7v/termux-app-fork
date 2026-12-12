package com.termux.app.notification;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Explicit, non-exported receiver for dismissal and activation without foregrounding the terminal. */
public final class TerminalNotificationReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        TerminalNotificationController.receive(intent);
    }
}
