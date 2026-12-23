package cn.garymb.ygomobile.ui.home;

import android.app.Activity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import cn.garymb.ygodata.YGOGameOptions;
import cn.garymb.ygomobile.YGOProActivityBase;
import cn.garymb.ygomobile.YGOStarter;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.network.P2pBridge;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.utils.YGOUtil;

/** Uses the same input panel as the server room-password dialog. */
final class P2pJoinDialog {
	private final Activity activity;
	private final String nickname;
	private final DialogPlus dialog;
	private final EditText input;
	private boolean connecting;

	P2pJoinDialog(Activity activity, String nickname) {
		this.activity = activity;
		this.nickname = nickname;
		dialog = new DialogPlus(activity);
		dialog.setTitle(R.string.p2p_room_code);
		dialog.setContentView(R.layout.dialog_edit_and_list);
		input = dialog.bind(R.id.room_name);
		input.setHint("");
		dialog.bind(R.id.room_list).setVisibility(View.GONE);
		dialog.bind(R.id.abt_room_list).setVisibility(View.GONE);
		dialog.setLeftButtonText(R.string.join_game);
		dialog.setLeftButtonListener((dlg, which) -> join());
		dialog.setRightButtonText(R.string.p2p_create_host);
		dialog.setRightButtonListener((dlg, which) -> createHost());
		input.setOnEditorActionListener((view, action, event) -> {
			if (action != EditorInfo.IME_ACTION_DONE) return false;
			join();
			return true;
		});
		dialog.setOnDismissListener(dlg -> {
			if (connecting) {
				connecting = false;
				P2pBridge.stop();
			}
		});
	}

	void show() {
		dialog.show();
	}

	void dismiss() {
		dialog.dismiss();
	}

	private boolean canStart() {
		if (connecting) return false;
		if (ResCheckTask.isCheckRunning()) {
			YGOUtil.show(R.string.dont_start_game);
			return false;
		}
		if (YGOProActivityBase.isDuelOrReplayBusy() || YGOStarter.isGameRunning(activity)) {
			YGOUtil.show(R.string.tip_return_to_duel);
			return false;
		}
		return true;
	}

	private void createHost() {
		if (!canStart()) return;
		dialog.dismiss();
		YGOStarter.startGame(activity, null, "-k", "-p2p-host");
	}

	private void join() {
		if (!canStart()) return;
		String code = input.getText().toString().trim();
		if (!code.startsWith("p2p://") || code.length() <= "p2p://".length()) {
			input.setError(activity.getString(R.string.p2p_invalid_code));
			return;
		}
		connecting = true;
		input.setEnabled(false);
		dialog.findViewById(R.id.button_ok).setEnabled(false);
		dialog.findViewById(R.id.button_cancel).setEnabled(false);
		dialog.showProgressBar();
		P2pBridge.join(code, (address, error) -> {
			connecting = false;
			if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) {
				P2pBridge.stop();
				return;
			}
			input.setEnabled(true);
			dialog.findViewById(R.id.button_ok).setEnabled(true);
			dialog.findViewById(R.id.button_cancel).setEnabled(true);
			dialog.hideProgressBar();
			if (error != null) {
				input.setError(error);
				return;
			}
			int separator = address.lastIndexOf(':');
			YGOGameOptions options = new YGOGameOptions();
			options.mServerAddr = address.substring(0, separator);
			options.mPort = Integer.parseInt(address.substring(separator + 1));
			options.mUserName = nickname;
			options.mRoomName = "";
			dialog.dismiss();
			YGOStarter.startGame(activity, options, "-k", "-p2p");
		});
	}
}
