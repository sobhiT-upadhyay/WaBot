package com.sobhit.wabot;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: one tap to pause or resume the bot from anywhere. */
public class PauseTile extends TileService {
    @Override public void onStartListening() { refresh(); }

    @Override public void onClick() {
        Prefs.setPaused(this, !Prefs.paused(this));       // resuming also clears any snooze
        WaListenerService.refreshFgsNotification(this);
        refresh();
    }

    private void refresh() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setLabel(Prefs.paused(this) ? "CalmPing paused" : "CalmPing active");
        t.setState(Prefs.paused(this) ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        t.updateTile();
    }
}
