package app.jardive.assistant;

import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Native Quick Settings Tile that summons Jardive's voice listener from the notification shade,
 * even when the Floating HUD Overlay toggle is switched OFF.
 */
public class JardiveTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setLabel(getString(R.string.jardive_qs_tile_label));
        boolean ready = Edition.screenReady();
        tile.setState(ready ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        Runnable summon = () -> {
            ScreenLayer layer = BuddyCore.get() == null ? null : BuddyCore.get().screen();
            if (layer != null && layer.assist(false)) {
                return;
            }
            Intent assist = new Intent(this, AssistActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivityAndCollapse(assist);
            } catch (Throwable ignored) {
                startActivity(assist);
            }
        };
        if (isLocked()) {
            unlockAndRun(summon);
        } else {
            summon.run();
        }
    }
}
