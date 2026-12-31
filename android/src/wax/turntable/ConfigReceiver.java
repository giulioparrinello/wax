package wax.turntable;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/**
 * Set up over adb. Only holders of the DUMP permission can send it, which means the adb shell.
 *   am broadcast -a wax.turntable.CONFIG -n wax.turntable/.ConfigReceiver
 *       [--es spotify_client ID --es spotify_refresh TOKEN] [--es spotify_logout 1] [--es set view=top,candle=9] [--ei timer_seconds 40]
 */
public class ConfigReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        SharedPreferences.Editor e = Options.prefs(c).edit();
        String client = i.getStringExtra("spotify_client"), refresh = i.getStringExtra("spotify_refresh"), set = i.getStringExtra("set");
        if (client != null && refresh != null) e.putString("sp_client", client).putString("sp_refresh", refresh);
        if (i.hasExtra("spotify_logout")) e.remove("sp_client").remove("sp_refresh");
        e.commit();
        if (set != null) {
            Options o = MainActivity.current != null ? MainActivity.current.options() : new Options(c);
            for (String kv : set.split(",")) {
                String[] p = kv.split("=", 2);
                if (p.length != 2 || !o.accepts(p[0], p[1])) { setResultData("bad option: " + kv); return; }
                o.set(p[0], p[1]);
            }
        }
        MainActivity.changed();
        if (i.hasExtra("timer_seconds")) MainActivity.seconds(i.getIntExtra("timer_seconds", 60));
        setResultData("ok");
    }
}
