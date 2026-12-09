package com.liskovsoft.smartyoutubetv2.tv.ui.playback.actions;

import android.content.Context;
import android.graphics.drawable.Drawable;

import androidx.core.content.ContextCompat;
import androidx.leanback.widget.Action;

/**
 * The player's Cast button (a file of this fork). Clicks reach CastController through onButtonClicked.
 */
public class CastAction extends Action {
    public CastAction(Context context) {
        super(app.castbridge.R.id.action_cast);
        Drawable icon = ContextCompat.getDrawable(context, app.castbridge.R.drawable.action_cast);
        setIcon(icon);
        setLabel1(context.getString(app.castbridge.R.string.castbridge_cast));
    }
}
