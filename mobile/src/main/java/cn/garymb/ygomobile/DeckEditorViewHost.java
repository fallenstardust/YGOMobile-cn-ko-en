package cn.garymb.ygomobile;
import cn.garymb.ygomobile.render.card.CardDetailPanel;

import android.view.View;

import cn.garymb.ygomobile.game.deck.DeckEditorManager;
import cn.garymb.ygomobile.game.engine.GameEngine;
import cn.garymb.ygomobile.lite.R;
import ocgcore.data.Card;

import java.util.List;

/**
 * === 卡组编辑器视图切换（对齐 gframe DeckBuilder 窗口的显示 / 关闭）===
 * 自 YGOProActivity 拆出：负责 layout_deck_editor / layout_deck_control 的显隐、
 * {@link DeckEditorManager} 的懒建与初始化、左侧卡片详情面板的编辑器模式切换，
 * 以及副卡组替换完成后回投 CTOS_DECK_UPDATE。对外入口仍是
 * {@link YGOProActivity#showDeckEditorView()}（hideGameUI / setWindowBackground /
 * updateBGM 等 UI 编排仍由门面提供）。
 */
class DeckEditorViewHost {

    private final YGOProActivity activity;

    DeckEditorViewHost(YGOProActivity activity) {
        this.activity = activity;
    }

    void show() {
        showInternal(false, false);
    }

    /**
     * 换 side 专用重新显示：与 {@link #show()} 同一套显隐编排，但**不重载“上次卡组”**——
     * 换侧编辑的是当前对局卡组，由 {@code applySidingScreen} 紧接着按席位快照载入；
     * 并先置入换侧会话，防止视图重绑期间（historyPanel.setup → syncContentFromSession）
     * 采纳卡组编辑页的未保存内容把编辑器刷成另一份卡组。
     */
    void showForSiding() {
        showInternal(false, true);
    }

    /**
     * 横竖屏切换专用的重新显示：与 show() 同样回显编辑器布局与侧栏，但管理器
     * 走 rebindAfterRotation 而非 initialize——旋转后实例常驻、内存态（当前卡组含
     * 未保存修改、卡包展示模式、搜索结果）仍在，initialize 的 loadLastDeck 会用
     * 持久化设置重载卡组，导致丢失当前卡组/卡包与修改状态。
     */
    void showForRotation() {
        showInternal(true, false);
    }

    private void showInternal(boolean rotationRebind, boolean siding) {
        // 旋转回显但管理器尚未建立（罕见：旋转前未进过编辑器）：无内存态可保留，
        // 退回完整 initialize 流程，避免 rebind 面对空卡组/未绑定视图
        boolean rebind = rotationRebind && activity.deckEditorManager != null;
        activity.setWindowBackground(Constants.CORE_SKIN_PATH + "/" + Constants.CORE_SKIN_BG_DECK);
        activity.getMainMenuDialog().hideMainMenu();
        activity.hideGameUI();
        if (activity.layoutGameContent != null) activity.layoutGameContent.setVisibility(View.VISIBLE);
        if (activity.layoutDeckEditor == null) {
            activity.layoutDeckEditor = activity.findViewById(R.id.layout_deck_editor);
        }
        if (activity.layoutDeckEditor != null) {
            activity.layoutDeckEditor.setVisibility(View.VISIBLE);
        }
        // 卡组编辑侧边按钮列统一使用 layout_deck_editor 内的悬浮副本：
        // 横向一行贴界面左下角，不挤压版面
        View sideButtons = activity.findViewById(R.id.layout_deck_side_buttons);
        if (sideButtons != null) sideButtons.setVisibility(View.VISIBLE);

        // 隐藏右侧决斗场区，让卡组编辑器占据其空间；
        // 竖屏顶部面板保留可见（承载卡片详情栏与 layout_deck_control 卡组操作按钮）
        if (activity.layoutGameRight != null) activity.layoutGameRight.setVisibility(View.GONE);
        activity.setGameTopPanelVisible(true);

        if (activity.layoutDeckControl == null) {
            activity.layoutDeckControl = activity.findViewById(R.id.layout_deck_control);
        }
        if (activity.layoutDeckControl != null) activity.layoutDeckControl.setVisibility(View.VISIBLE);

        // 立刻显示左侧卡片详情面板（默认内容），并切换为卡组编辑器模式
        //（旋转重建时卡片详情回显卡由 YGOProActivity.rebuildUiForOrientation 末尾
        // 统一经 restoreAfterRebind 恢复，不在此处重复处理）
        activity.cardDetailPanel.enterDeckEditorMode();

        if (activity.deckEditorManager == null) {
            activity.deckEditorManager = new DeckEditorManager(activity, activity.imageLoader,
                    activity.cardDetailPanel);
            activity.deckEditorManager.setListener(new DeckEditorManager.DeckEditorListener() {
                @Override
                public void onDeckModified() {
                }

                @Override
                public void onDeckSaved() {
                }

                @Override
                public void onExitEditor() {
                    hide();
                    activity.getMainMenuDialog().restoreMainMenu();
                }

                @Override
                public void onCardSelected(Card card) {
                }

                @Override
                public void onSearchResultsUpdated(int count) {
                }

                @Override
                public void onSideDeckFinished(List<Integer> main, List<Integer> extra, List<Integer> side) {
                    boolean solo = activity.engine != null && activity.engine.soloMode;
                    if (activity.engine != null) {
                        // 先把换侧结果回写为该席位“当前对局卡组”：第 2/3 局之间再换 side 时
                        // 编辑器以它为起点（磁盘 ydk 仍是原始卡组，换侧结果不落盘）
                        int seat = solo ? Math.max(0, activity.engine.soloSideSession - 1) : 0;
                        activity.engine.updateMatchDeck(seat, main, extra, side);
                        activity.engine.sendDeckUpdate(main, extra, side);
                    }
                    // Solo match 换 side：改由客户端本地逐席位驱动，不再依赖服务端每提交一份
                    // 回一条 CHANGE_SIDE 的跨端回环（该回环在共享连接上重入时序脆弱，导致点“完成”
                    // 后无响应、无法切到下一席位）。提交一份后，若仍有席位待换，直接延后重新载入
                    // 下一席位；required 与服务端一致：TAG 4 份、其余 2 份。
                    if (solo) {
                        int required = activity.engine.gameMode == 2 ? 4 : 2;
                        if (activity.engine.soloSideSession < required) {
                            // applySidingScreen 内含 showDeckEditorView → 编辑器重绑，
                            // 直接在点击回调栈内重入会破坏当前布局，故延后到本帧之后执行；
                            // 延后期间可能已断线/退出（状态离开 SIDING），不再重开编辑器
                            activity.engine.mainHandler.post(() -> {
                                if (activity.engine != null
                                        && activity.engine.getState() == GameEngine.GameState.SIDING
                                        && activity.engineCallback != null) {
                                    activity.engineCallback.applySidingScreen();
                                }
                            });
                            return;
                        }
                    }
                    // 副卡组替换完成（非 solo，或 solo 已全部席位提交完毕）：
                    // 退出副卡组模式并隐藏整个卡组编辑器布局，等待服务端就绪后的下一局 STOC_DUEL_START
                    //（非 solo 则等待对侧玩家换完）。全部席位换完后服务端收齐 required 份会直接下发
                    // DUEL_START 进入 match 下一局。
                    if (activity.deckEditorManager != null) {
                        activity.deckEditorManager.exitSideMode();
                    }
                    hide();
                    // 与隐藏编辑器同一帧把决斗场区接回（用户规格）：否则换 side 提交后到下一局开始
                    // 之间会剩一帧“编辑器已收、GL 决斗场视图与聊天输入行仍隐”的中间态——
                    // 竖屏下顶部面板成为内容区唯一带权重的可见子 View 而被顶成整屏高
                    activity.restoreDuelAreaAfterSideSwap();
                }
            });
        }
        if (activity.layoutDeckEditor != null) {
            if (siding && activity.deckEditorManager != null) {
                // 视图重绑前先置换侧会话：historyPanel.setup 的补同步不得采纳共享历史内容
                activity.deckEditorManager.beginSideSwapSession();
            }
            if (rebind) {
                // 旋转重绑：把旧视图树上的检索条件与另存草稿带回新视图树（用户规格：旋转保持输入）
                activity.deckEditorManager.rebindAfterRotation(activity.layoutDeckEditor, true);
            } else if (siding) {
                // 换侧不重载 lastdeck：保留当前内存卡组（由 applySidingScreen 按席位快照覆盖）；
                // 换侧是全新会话，不回灌上一次编辑的检索条件/另存草稿
                activity.deckEditorManager.rebindAfterRotation(activity.layoutDeckEditor, false);
            } else {
                activity.deckEditorManager.initialize(activity.layoutDeckEditor);
            }
        }
        // 卡组编辑器（含副卡组替换）布局已显示：切换 DECK 场景（对齐 Game::playBGM 的 is_building 分支）
        activity.updateBGM();
        // 卡组编辑属聊天抑制场景（对齐 gframe is_building 隐藏 wChat）：隐藏聊天输入框与开关
        activity.updateChatUIVisibility();
        // 场景名必须在本方法末尾上报：showInternal 开头的 hideGameUI 会把场景打回「菜单与大厅」，
        // 而此刻 layout_deck_editor 已可见，才能核算出「决斗内卡组编辑」
        activity.updateCrashScene();
    }

    void hide() {
        // 退出卡组编辑：收口批量勾选模式（清空勾选与打勾图标，下次进入编辑器回到单卡语义），
        // 并摘除对共享卡组历史的监听（下次 show 经 initialize/rebind 重新挂上）。
        // 换 side 会话也在此收口：决斗中途断开/退出时不会有人再调 exitSideMode，
        // 残留的换侧态会让下次编辑一直误以为还在换 side 而完全不落卡组修改历史（方法内幂等）
        if (activity.deckEditorManager != null) {
            activity.deckEditorManager.exitSideMode();
            activity.deckEditorManager.exitBatchSelectionMode();
            activity.deckEditorManager.releaseHistoryListener();
            // “模拟起手”是独立 Dialog 窗体，不随编辑器布局收起：退出编辑/换侧时一并收口
            activity.deckEditorManager.dismissOpeningHandDialog();
        }
        if (activity.layoutDeckEditor != null) {
            activity.layoutDeckEditor.setVisibility(View.GONE);
        }
        // 退出卡组编辑器收起侧边按钮列（防止残留可见）
        View v = activity.findViewById(R.id.layout_deck_side_buttons);
        if (v != null) v.setVisibility(View.GONE);
        if (activity.layoutDeckControl != null) activity.layoutDeckControl.setVisibility(View.GONE);
        // 退出卡组编辑：清除关键词导航器，使卡详描述高亮词点击恢复为决斗态的 KeywordCardListDialog 弹窗
        if (activity.cardDetailPanel != null) {
            activity.cardDetailPanel.setDeckKeywordNavigator(null);
            // 同步清除关联卡列表展示器，退出后关联卡恢复为决斗态 KeywordCardListDialog 弹窗
            activity.cardDetailPanel.setDeckCardListHandler(null);
            // 同样摘除卡组编辑检索词供体：退出编辑后不得把卡组检索词高亮带进决斗卡详
            activity.cardDetailPanel.setKeywordHighlightSource(null);
        }
        activity.cardDetailPanel.exitDeckEditorMode();
        // 卡组编辑器隐藏后重算场景（无其他布局显示 → MENU）
        activity.updateBGM();
        // layoutDeckEditor 已置 GONE、btnChat 被 exitDeckEditorMode 重绑为默认可见：
        // 按退出后的实际场景重算聊天输入框与开关显隐
        activity.updateChatUIVisibility();
        // 编辑器已收起：场景名跟着回到实际显示的那一层（决斗进行中→决斗场，否则菜单/大厅），
        // 必须排在 exitBatchSelectionMode 之后，否则批量勾选子态会把场景写回已退出的编辑器
        activity.updateCrashScene();
    }
}
