package fond.app;

import android.content.*;

/** Startet Fond nach dem Hochfahren (zusätzlich zur Rolle als Startbildschirm). */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        c.startActivity(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
