package cn.garymb.ygomobile.network;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.Button;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.YGOUtil;

public final class P2pShare {
	private static String lastAutoCopiedCode;
	private P2pShare() {}

	public static void show(Context context, Button button) {
		start(context, button, true);
	}

	public static void enable(Context context, Button button) {
		start(context, button, false);
	}

	private static void start(Context context, Button button, boolean showDialog) {
		button.setEnabled(false);
		P2pBridge.host((code, error) -> {
			button.setEnabled(true);
			if (context instanceof android.app.Activity) {
				android.app.Activity activity = (android.app.Activity) context;
				if (activity.isFinishing() || activity.isDestroyed()) return;
			}
			if (error != null || code == null || code.isEmpty()) {
				YGOUtil.show(error != null ? error : context.getString(R.string.p2p_enable_failed));
				return;
			}
			if (!code.equals(lastAutoCopiedCode) && copyRoomCode(context, code)) {
				lastAutoCopiedCode = code;
			}
			if (!showDialog) return;
			new AlertDialog.Builder(context).setTitle("P2P")
				.setMessage(code)
				.setPositiveButton(android.R.string.copy, (dialog, which) -> {
					copyRoomCode(context, code);
				}).setNegativeButton(android.R.string.cancel, null).show();
		});
	}

	private static boolean copyRoomCode(Context context, String code) {
		try {
			ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
			if (clipboard != null) {
				clipboard.setPrimaryClip(ClipData.newPlainText("P2P", code));
				YGOUtil.show(R.string.p2p_code_copied);
				return true;
			}
		} catch (RuntimeException ignored) {
		}
		YGOUtil.show(R.string.p2p_copy_failed);
		return false;
	}
}
