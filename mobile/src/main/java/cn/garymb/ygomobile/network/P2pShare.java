package cn.garymb.ygomobile.network;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.YGOUtil;

/** P2P 监听房间开启与房间码自动复制（建主勾选“启用 P2P”的房间入房后自动调用）。 */
public final class P2pShare {
	private static String lastAutoCopiedCode;
	private P2pShare() {}

	public static void enable(Context context) {
		P2pBridge.host((code, error) -> {
			if (context instanceof Activity) {
				Activity activity = (Activity) context;
				if (activity.isFinishing() || activity.isDestroyed()) return;
			}
			if (error != null || code == null || code.isEmpty()) {
				YGOUtil.show(error != null ? error : context.getString(R.string.p2p_enable_failed));
				return;
			}
			if (!code.equals(lastAutoCopiedCode) && copyRoomCode(context, code)) {
				lastAutoCopiedCode = code;
			}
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
