package cn.garymb.ygomobile.ui.cards.deck_square;


import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.viewpager2.adapter.FragmentStateAdapter;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.tabs.TabLayout;
import com.google.android.material.tabs.TabLayoutMediator;

import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.utils.YGODeckDialogUtil;

public class DeckManageDialog extends DialogFragment implements YGODeckDialogUtil.OnDeckDialogListener {

    //所有入口统一使用同一个tag，保证任何入口都能复用同一个被隐藏的对话框实例
    public static final String DIALOG_TAG = "pagerDialog";

    private int initialTabPosition = 0;
    private String searchKeyword = null;

    private ViewPager2 viewPager;

    //对话框是否处于“手动隐藏”状态。DialogFragment.onStart()会无条件调用mDialog.show()，
    //因此当Activity重新可见时（从后台/历史记录切回、息屏再亮屏），需要依据本标记把对话框重新隐藏
    private boolean keepHidden = false;
    /** 从隐藏恢复显示时在线备份列表页尚未创建的话，待其创建时强制刷新一次服务器列表 */
    private boolean pendingOnlineRefresh = false;

    /**
     * 打开卡组管理对话框：若该对话框之前已打开过且只是被隐藏，则直接恢复显示；否则创建新的对话框
     */
    public static void showDeckManageDialog(FragmentManager manager, YGODeckDialogUtil.OnDeckMenuListener listener, int initialTabPosition, String searchKeyword) {
        DeckManageDialog dialog = (DeckManageDialog) manager.findFragmentByTag(DIALOG_TAG);
        if (dialog != null && dialog.isAdded() && dialog.getDialog() != null) {
            dialog.restore(initialTabPosition, searchKeyword);
            return;
        }
        new DeckManageDialog(listener, initialTabPosition, searchKeyword).show(manager, DIALOG_TAG);
    }

    /**
     * 恢复显示被隐藏的对话框，不重新构筑布局；
     * 若调用方指定了新的页签/搜索关键词（如从战绩页带卡组名打开），则在现有实例上切换到该状态
     */
    private void restore(int tabPosition, String keyword) {
        Dialog dialog = getDialog();
        if (dialog == null) {
            return;
        }
        //主动打开对话框，清除手动隐藏标记
        keepHidden = false;
        dialog.show();
        if (keyword != null && !keyword.isEmpty()) {
            searchKeyword = keyword;
            for (Fragment fragment : getChildFragmentManager().getFragments()) {
                if (fragment instanceof DeckSquareFragment) {
                    ((DeckSquareFragment) fragment).searchDeck(keyword);
                    break;
                }
            }
        }
        if (viewPager != null && tabPosition > 0 && tabPosition < 3) {
            viewPager.setCurrentItem(tabPosition, false);
        }
        //对话框为隐藏复用，重新打开时刷新本地卡组分类与卡组列表（外部修改 deck 目录后同步），
        //同时按当前实际加载的卡组重算选中高亮，避免残留此前高亮导致无法被点击重新加载
        refreshLocalDeckList();
        //每次从隐藏变成显示都刷新一次在线备份列表
        refreshOnlineDeckList();
    }

    /**
     * 通知“本地卡组”页签根据当前实际加载的卡组重新刷新选中高亮，不重建分类列表。
     * 若对话框尚未创建或页签视图未构建，则由其onCreateView用最新数据构建，此处无需处理。
     */
    public void refreshLocalDeckSelection() {
        if (getChildFragmentManager() == null) {
            return;
        }
        for (Fragment fragment : getChildFragmentManager().getFragments()) {
            if (fragment instanceof DeckSelectFragment) {
                ((DeckSelectFragment) fragment).refreshCurrentDeckSelection();
                break;
            }
        }
    }

    public void onDismiss() {
        // 只隐藏对话框而不销毁，保留内部状态，下次打开时直接恢复显示
        keepHidden = true;
        Dialog dialog = getDialog();
        if (dialog != null) {
            dialog.hide();
        }
    }

    public void onShow() {
    }

    /**
     * 通知“本地卡组”页签刷新卡组列表，使被隐藏复用的对话框在卡组发生增删改后仍与磁盘保持一致。
     * 若对话框尚未创建或页签视图未构建，则由其onCreateView在显示时用最新数据构建，此处无需处理。
     */
    public void refreshLocalDeckList() {
        if (getChildFragmentManager() == null) {
            return;
        }
        for (Fragment fragment : getChildFragmentManager().getFragments()) {
            if (fragment instanceof DeckSelectFragment) {
                ((DeckSelectFragment) fragment).refreshDeckList();
                break;
            }
        }
    }

    /**
     * 刷新“我的在线备份”页签：视图已创建则直接强制重拉服务器列表；
     * 尚未创建（或视图已销毁）则记下待刷新标记，交由页面创建时消费。
     */
    public void refreshOnlineDeckList() {
        pendingOnlineRefresh = true;
        if (getChildFragmentManager() == null) {
            return;
        }
        for (Fragment fragment : getChildFragmentManager().getFragments()) {
            if (fragment instanceof DeckSquareMyDeckFragment && fragment.getView() != null) {
                pendingOnlineRefresh = false;
                ((DeckSquareMyDeckFragment) fragment).refreshOnlineDeckList();
                return;
            }
        }
    }

    /** 在线备份页创建时取走并清除待强制刷新标记 */
    public boolean consumeOnlineRefreshPending() {
        boolean pending = pendingOnlineRefresh;
        pendingOnlineRefresh = false;
        return pending;
    }

    private YGODeckDialogUtil.OnDeckMenuListener mOnDeckMenuListener;

    /**
     * 仅供系统在Activity重建时反射实例化本Fragment使用，业务代码请使用带监听器的构造方法
     */
    public DeckManageDialog() {
        super();
    }

    public DeckManageDialog(YGODeckDialogUtil.OnDeckMenuListener onDeckMenuListener) {
        this(onDeckMenuListener, 0, null);
    }

    public DeckManageDialog(YGODeckDialogUtil.OnDeckMenuListener onDeckMenuListener, int initialTabPosition, String searchKeyword) {
        super();
        mOnDeckMenuListener = onDeckMenuListener;
        this.initialTabPosition = initialTabPosition;
        this.searchKeyword = searchKeyword;
    }

    public String getSearchKeyword() {
        return searchKeyword;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            //进程被系统回收后从历史记录恢复Activity时，FragmentManager会尝试恢复本对话框，
            //但监听器等状态已丢失，因此标记隐藏并直接移除，不恢复显示
            keepHidden = true;
            dismissAllowingStateLoss();
        }
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        //用非浮动全屏对话框主题：浮动窗口会被系统按输入法做父框收缩（INSET_PARENT_FRAME_BY_IME）
        //再叠加 pan，键盘动画期间窗口逐帧变形，导致输入法上下闪动后固定不下来
        return new Dialog(requireContext(), R.style.AppTheme_DeckManageDialog) {
            @Override
            public void onBackPressed() {
                // 返回键只隐藏对话框窗口而不销毁，保留当前页签、搜索关键词等状态
                onDismiss();
            }
        };
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.dialog_deck_manager, container, false);
    }


    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        viewPager = view.findViewById(R.id.deck_view_pager);
        TabLayout tabLayout = view.findViewById(R.id.deck_manager_tab_layout);
        viewPager.setUserInputEnabled(true);
        
        ViewPagerAdapter adapter = new ViewPagerAdapter(this, mOnDeckMenuListener, this);
        viewPager.setAdapter(adapter);

        new TabLayoutMediator(tabLayout, viewPager,
                new TabLayoutMediator.TabConfigurationStrategy() {
                    @Override
                    public void onConfigureTab(@NonNull TabLayout.Tab tab, int position) {
                        switch (position) {
                            case 0:
                                tab.setIcon(R.drawable.ic_deck_box);
                                tab.setText(R.string.local_deck);
                                break;
                            case 1:
                                tab.setIcon(R.drawable.ic_deck_square);
                                tab.setText(R.string.deck_square);
                                break;
                            case 2:
                                tab.setIcon(R.drawable.my_deck_square);
                                tab.setText(R.string.my_deck_online);
                                break;
                        }
                    }
                }).attach();

        if (initialTabPosition > 0 && initialTabPosition < 3) {
            viewPager.setCurrentItem(initialTabPosition, false);
        }
        //首次打开同样刷新一次本地分类与卡组列表，使外部修改 deck 目录即时可见
        view.post(this::refreshLocalDeckList);
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        if (dialog == null) {
            return;
        }
        if (keepHidden) {
            //DialogFragment.onStart()会无条件重新显示对话框，对手动隐藏的对话框需要再次隐藏，
            //避免从后台/历史记录切回时意外重新显示
            dialog.hide();
            return;
        }
        Window window = dialog.getWindow();
        if (window != null) {
            //键盘只让窗口按 adjustResize 收缩（与普通页面一致），不再叠加 pan/父框收缩
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            window.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            );
        }
    }

    private static class ViewPagerAdapter extends FragmentStateAdapter {

        private YGODeckDialogUtil.OnDeckMenuListener mOnDeckMenuListener;
        private YGODeckDialogUtil.OnDeckDialogListener onDeckDialogListener;

        public ViewPagerAdapter(@NonNull Fragment fragment, YGODeckDialogUtil.OnDeckMenuListener listener, YGODeckDialogUtil.OnDeckDialogListener dialogListener) {
            super(fragment);
            mOnDeckMenuListener = listener;
            onDeckDialogListener = dialogListener;
        }

        @NonNull
        @Override
        public Fragment createFragment(int position) {
            switch (position) {
                case 0:
                    return new DeckSelectFragment(mOnDeckMenuListener, onDeckDialogListener);
                case 1:
                    return new DeckSquareFragment(mOnDeckMenuListener, onDeckDialogListener);
                case 2:
                    return new DeckSquareMyDeckFragment(mOnDeckMenuListener, onDeckDialogListener);
                default:
                    throw new IllegalArgumentException();
            }
        }

        @Override
        public int getItemCount() {
            return 3;
        }

    }
}