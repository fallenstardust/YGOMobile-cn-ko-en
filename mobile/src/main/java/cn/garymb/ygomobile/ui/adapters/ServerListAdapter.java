package cn.garymb.ygomobile.ui.adapters;

import static cn.garymb.ygomobile.utils.BitmapUtil.getPaint;

import android.content.Context;
import android.graphics.Paint;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;

import com.chad.library.adapter.base.viewholder.BaseViewHolder;
import com.tubb.smrv.SwipeHorizontalMenuLayout;

import org.greenrobot.eventbus.EventBus;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.bean.ServerInfo;
import cn.garymb.ygomobile.bean.events.ServerInfoEvent;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.network.P2pSettings;
import cn.garymb.ygomobile.utils.ServerUtil;

public class ServerListAdapter extends BaseRecyclerAdapterPlus<ServerInfo, BaseViewHolder> {
    private static final int VIEW_TYPE_SERVER = 0;
    private static final int VIEW_TYPE_P2P = 1;

    public interface OnP2pActionListener {
        void onP2pJoinClick();

        void onP2pEditClick();
    }

    private OnP2pActionListener p2pActionListener;

    public ServerListAdapter(Context context) {
        super(context, R.layout.item_home_server_info_swipe);
        bindMenu();
    }

    public void setOnP2pActionListener(OnP2pActionListener listener) {
        p2pActionListener = listener;
    }

    @Override
    protected int getDefItemViewType(int position) {
        if (position >= 0 && position < getData().size()) {
            ServerInfo info = getData().get(position);
            if (info != null && info.isP2pEntry()) {
                return VIEW_TYPE_P2P;
            }
        }
        return VIEW_TYPE_SERVER;
    }

    @Override
    protected com.chad.library.adapter.base.viewholder.BaseViewHolder onCreateDefViewHolder(
            ViewGroup parent, int viewType) {
        int layoutResId = viewType == VIEW_TYPE_P2P
                ? R.layout.item_home_p2p
                : R.layout.item_home_server_info_swipe;
        return createBaseViewHolder(parent, layoutResId);
    }

//    @Override
//    public ServerInfoViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
//        return new ServerInfoViewHolder(inflate(R.layout.item_server_info_swipe, parent, false));
//    }

//    @Override
//    public void onBindViewHolder(ServerInfoViewHolder holder, int position) {
//        ServerInfo item = getItem(position);
//        holder.serverName.setText(item.getName());
//        holder.serverIp.setText(item.getServerAddr());
//        holder.userName.setText(item.getPlayerName());
//        holder.serverPort.setText(String.valueOf(item.getPort()));
//        holder.iv_fond.setOnClickListener((v) -> {
//            DialogPlus builder = new DialogPlus(getContext());
//            builder.setTitle(R.string.OpenTIP);
//            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
//                builder.setMessage(context.getString(R.string.join_helper_tip1) + context.getString(R.string.join_helper_tip2));
//                builder.setLeftButtonText(R.string.Open_Alert_Window);
//                builder.setLeftButtonListener((dlg, s) -> {
//                    getContext().startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.getPackageName())));
//                    dlg.dismiss();
//                });
//            } else {
//                builder.setMessage(R.string.join_helper_tip1);
//            }
//            builder.show();
//        });
//        if (position == 0) {
//            holder.iv_fond.setBackgroundResource(R.drawable.cube);
//        } else {
//            holder.iv_fond.setBackgroundResource(R.drawable.cube2);
//        }
//        bindMenu(holder, position);
//    }

    public void bindMenu() {
        addChildClickViewIds(R.id.smContentView, R.id.btn_edit_delete, R.id.btn_delete, R.id.iv_fond);
        setOnItemChildClickListener((adapter, view, position) -> {
            ServerInfo serverInfo = (ServerInfo) adapter.getData().get(position);
            switch (view.getId()) {
                case R.id.smContentView:
                    ServerInfoEvent serverInfoEvent = new ServerInfoEvent(position, false, serverInfo);
                    serverInfoEvent.join = true;
                    EventBus.getDefault().post(serverInfoEvent);//在cn.garymb.ygomobile.ui.home.HomeFragment.onServerInfoEvent监听
                    SwipeHorizontalMenuLayout menuLayout = (SwipeHorizontalMenuLayout) adapter.getViewByPosition(position, R.id.swipe_layout);
                    if (menuLayout.isMenuOpen()) {
                        menuLayout.smoothCloseMenu();
                    }
                    break;
                case R.id.btn_edit_delete:
                    EventBus.getDefault().post(new ServerInfoEvent(position, false, serverInfo));
                    SwipeHorizontalMenuLayout menuLayout1 = (SwipeHorizontalMenuLayout) adapter.getViewByPosition(position, R.id.swipe_layout);
                    if (menuLayout1.isMenuOpen()) {
                        menuLayout1.smoothCloseMenu();
                    }
                    break;
                case R.id.btn_delete:
                    EventBus.getDefault().post(new ServerInfoEvent(position, true, serverInfo));
                    SwipeHorizontalMenuLayout menuLayout2 = (SwipeHorizontalMenuLayout) adapter.getViewByPosition(position, R.id.swipe_layout);

                    if (menuLayout2.isMenuOpen()) {
                        menuLayout2.smoothCloseMenu();
                    }
                    break;/*
                case R.id.iv_fond:
                    DialogPlus builder = new DialogPlus(getContext());
                    builder.setTitle(R.string.OpenTIP);
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                        builder.setMessage(context.getString(R.string.join_helper_tip1) + context.getString(R.string.join_helper_tip2));
                        builder.setLeftButtonText(R.string.Open_Alert_Window);
                        builder.setLeftButtonListener((dlg, s) -> {
                            getContext().startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.getPackageName())));
                            dlg.dismiss();
                        });
                    } else {
                        builder.setMessage(R.string.join_helper_tip1);
                    }
                    builder.show();
                    break;*/
            }
        });
    }

    @Override
    // 注：本类继承 BaseRecyclerAdapterPlus，其嵌套类型 BaseViewHolder（RecyclerView.ViewHolder 子类）
    // 在类体作用域内遮蔽了 import 的 chad BaseViewHolder，所以此处必须写全限定名
    protected void convert(@NonNull com.chad.library.adapter.base.viewholder.BaseViewHolder baseViewHolder, ServerInfo serverInfo) {
        if (serverInfo.isP2pEntry()) {
            bindP2pEntry(baseViewHolder);
            return;
        }
        int position = baseViewHolder.getAdapterPosition()
                - getHeaderLayoutCount();
        baseViewHolder.setText(R.id.server_name, serverInfo.getName());
        baseViewHolder.setText(R.id.server_desc, serverInfo.getDesc());
        baseViewHolder.setText(R.id.text_ip, serverInfo.getServerAddr());
        baseViewHolder.setText(R.id.text_player, serverInfo.getPlayerName());
        baseViewHolder.setText(R.id.text_port, String.valueOf(serverInfo.getPort()));

        if (isFirstServerAt(position)) {
            baseViewHolder.findView(R.id.iv_fond).setVisibility(View.VISIBLE);
        } else {
            baseViewHolder.findView(R.id.iv_fond).setVisibility(View.GONE);
        }

        if (ServerUtil.isPreServer(serverInfo.getPort(), serverInfo.getServerAddr())) {
            if (!AppsSettings.get().isReadExpansions() || ServerUtil.exCardState != ServerUtil.ExCardState.UPDATED) {
                Paint paint = getPaint(0);
                baseViewHolder.getView(R.id.swipe_layout).setLayerType(View.LAYER_TYPE_HARDWARE, paint);
            } else {
                Paint paint = getPaint(1);
                baseViewHolder.getView(R.id.swipe_layout).setLayerType(View.LAYER_TYPE_HARDWARE, paint);
            }
        } else {//假设先行卡item在某个postion，将其设为灰色后，如果移动先行卡item，填充该位置的其他item仍是灰色，因此需要显式设置
            Paint paint = getPaint(1);
            baseViewHolder.getView(R.id.swipe_layout).setLayerType(View.LAYER_TYPE_HARDWARE, paint);
        }
    }

    private void bindP2pEntry(com.chad.library.adapter.base.viewholder.BaseViewHolder baseViewHolder) {
        baseViewHolder.setText(R.id.p2p_player_name, P2pSettings.nickname());
        baseViewHolder.getView(R.id.action_p2p).setOnClickListener(v -> {
            if (p2pActionListener != null) {
                p2pActionListener.onP2pJoinClick();
            }
        });
        baseViewHolder.getView(R.id.p2p_edit).setOnClickListener(v -> {
            if (p2pActionListener != null) {
                p2pActionListener.onP2pEditClick();
            }
        });
    }

    /** 只给列表中的第一个真实服务器条目显示置顶标记（P2P 邀请码约战入口不计入） */
    private boolean isFirstServerAt(int position) {
        if (position < 0 || position >= getData().size()) {
            return false;
        }
        for (int i = 0; i < getData().size(); i++) {
            ServerInfo info = getData().get(i);
            if (info != null && !info.isP2pEntry()) {
                return i == position;
            }
        }
        return false;
    }
}

