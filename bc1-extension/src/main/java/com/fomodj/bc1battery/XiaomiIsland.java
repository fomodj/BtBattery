package com.fomodj.bc1battery;

import android.app.Notification;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

final class XiaomiIsland {
    private static final String ICON = "miui.focus.pic_bc1_battery";
    private static final Uri API = Uri.parse("content://miui.statusbar.notification.public");

    private XiaomiIsland() {}

    static boolean available(Context context) {
        if (Settings.System.getInt(context.getContentResolver(), "notification_focus_protocol", 0) < 3) return false;
        Bundle query = new Bundle();
        query.putString("package", context.getPackageName());
        try {
            Bundle response = context.getContentResolver().call(API, "canShowFocus", null, query);
            return response != null && response.getBoolean("canShowFocus", false);
        } catch (IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    static void decorate(Context context, Notification notification, String name, BatteryProtocol.Levels levels) {
        try {
            JSONObject icon = new JSONObject().put("type", 1).put("pic", ICON);
            String compact = "L" + BatteryProtocol.Levels.format(levels.left()) + " R" + BatteryProtocol.Levels.format(levels.right());
            JSONObject text = new JSONObject().put("title", compact).put("useHighLight", false);
            JSONObject first = new JSONObject().put("type", 1).put("picInfo", icon).put("textInfo", text);
            JSONObject large = new JSONObject().put("imageTextInfoLeft", first);
            JSONObject small = new JSONObject().put("picInfo", icon);
            JSONObject island = new JSONObject().put("bigIslandArea", large).put("smallIslandArea", small);
            JSONObject base = new JSONObject().put("title", name).put("content", levels.text()).put("type", 2);
            JSONObject focus = new JSONObject().put("protocol", 1).put("business", "bc1_battery")
                    .put("islandFirstFloat", false).put("enableFloat", false).put("updatable", true)
                    .put("filterWhenNoPermission", false).put("param_island", island).put("baseInfo", base);
            Bundle icons = new Bundle();
            icons.putParcelable(ICON, Icon.createWithResource(context, R.drawable.ic_bc1_battery));
            notification.extras.putBundle("miui.focus.pics", icons);
            notification.extras.putString("miui.focus.param", new JSONObject().put("param_v2", focus).toString());
        } catch (JSONException malformed) {
            // A standard notification still shows both readings.
        }
    }
}
