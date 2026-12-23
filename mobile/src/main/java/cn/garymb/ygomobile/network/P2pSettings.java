package cn.garymb.ygomobile.network;

import android.content.Context;
import android.content.SharedPreferences;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.Constants;

public final class P2pSettings {
	public static final String DEFAULT_RELAY = "https://p2p.ygopro3.cn";

	private P2pSettings() {}

	private static SharedPreferences preferences() {
		return App.get().getSharedPreferences("p2p", Context.MODE_PRIVATE);
	}

	public static String relayUrl() {
		return preferences().getString("relay", DEFAULT_RELAY);
	}

	public static String nickname() {
		return preferences().getString("nickname", Constants.PlayerName);
	}

	public static void save(String relay, String nickname) {
		preferences().edit().putString("relay", relay).putString("nickname", nickname).apply();
	}
}
