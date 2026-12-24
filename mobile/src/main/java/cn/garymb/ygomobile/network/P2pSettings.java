package cn.garymb.ygomobile.network;

import android.content.Context;
import android.content.SharedPreferences;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.Constants;

public final class P2pSettings {
	private P2pSettings() {}

	private static SharedPreferences preferences() {
		return App.get().getSharedPreferences("p2p", Context.MODE_PRIVATE);
	}

	public static String nickname() {
		return preferences().getString("nickname", Constants.PlayerName);
	}

	public static void saveNickname(String nickname) {
		preferences().edit().putString("nickname", nickname).apply();
	}
}
