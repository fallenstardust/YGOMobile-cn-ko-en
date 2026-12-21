package cn.garymb.ygomobile.network;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.Button;

public final class P2pShare {
	private P2pShare() {}

	public static void show(Context context, Button button) {
		button.setEnabled(false);
		P2pBridge.host((code, error) -> {
			button.setEnabled(true);
			if (context instanceof android.app.Activity) {
				android.app.Activity activity = (android.app.Activity) context;
				if (activity.isFinishing() || activity.isDestroyed()) return;
			}
			if (error != null) {
				new AlertDialog.Builder(context).setMessage(error).setPositiveButton(android.R.string.ok, null).show();
				return;
			}
			new AlertDialog.Builder(context).setTitle("P2P")
				.setMessage(code)
				.setPositiveButton(android.R.string.copy, (dialog, which) -> {
					ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
					if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("P2P", code));
				}).setNegativeButton(android.R.string.cancel, null).show();
		});
	}
}
