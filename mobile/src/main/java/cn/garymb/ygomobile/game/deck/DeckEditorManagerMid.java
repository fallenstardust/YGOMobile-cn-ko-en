package cn.garymb.ygomobile.game.deck;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.SparseArray;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.bean.DeckInfo;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.CardLoader;
import cn.garymb.ygomobile.loader.DeckLoader;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.render.card.CardDetailPanel;
import cn.garymb.ygomobile.render.field.TextureLoader;
import cn.garymb.ygomobile.audio.SoundManager;
import cn.garymb.ygomobile.ui.cards.deck.CardTypeImage;
import cn.garymb.ygomobile.ui.cards.deck.DeckHistory;
import cn.garymb.ygomobile.ui.cards.deck.DeckOpeningHandDialog;
import cn.garymb.ygomobile.ui.cards.deck.DeckUtils;
import cn.garymb.ygomobile.ui.cards.deck.ImageTop;
import cn.garymb.ygomobile.ui.cards.deck.MyDeckItem;
import cn.garymb.ygomobile.ui.cards.deck.OpeningHandBotDuel;
import cn.garymb.ygomobile.ui.cards.deck_square.DeckSquareApiUtil;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginToken;
import cn.garymb.ygomobile.ui.dialogs.deck.DeckSelectorDialog;
import cn.garymb.ygomobile.ui.dialogs.duel.YesOrNoDialog;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.ui.widget.CardGroupView;
import cn.garymb.ygomobile.ui.widget.CardView;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.YGOProActivity;
import ocgcore.StringManager;
import ocgcore.data.Card;
import ocgcore.data.LimitList;
import ocgcore.enums.LimitType;


/**
 * Middle layer of the deck editor split chain (DeckEditorManagerBase <-
 * DeckEditorManagerMid <- DeckEditorManager). Owns the view binding and
 * assembly: findViewById wiring, label/button texts and click listeners,
 * recycler/grid setup, the pack-mode layout passthrough, the deck
 * selector dialog, the exit-editor confirm flow and the siding screen
 * state application.
 */
abstract class DeckEditorManagerMid extends DeckEditorManagerBase {

    /** 对局内“模拟起手”弹窗；同时只保留一个实例 */
    private DeckOpeningHandDialog openingHandDialog;
    /** 侧边按钮列的「随机/指定起手」键（只显示图标）：与设置/音乐同列，竖屏同行 */
    private ImageView btnDeckOpeningHand;

    /**
     * 只读（人机卡组）与卡包展示不提供随机起手：与保存/清空等编辑键同口径整体收起。
     * 不写在基类 refreshReadonly 里，避免把按钮字段/接线跨层带到基类
     */
    @Override
    public void refreshReadonly() {
        super.refreshReadonly();
        if (btnDeckOpeningHand != null) {
            btnDeckOpeningHand.setVisibility(isReadonly || isPackMode ? View.GONE : View.VISIBLE);
            refreshOpeningHandButton();
        }
    }

    public void terminate() {
        // 卡组选择窗是独立 PopupWindow，不随编辑器退出自动收起：先关闭它，
        // 再走放弃确认（确认框也不被子窗遮挡）
        if (deckSelectorDialog != null) deckSelectorDialog.dismiss();
        if (isModified && !isReadonly) {
            // “退出编辑”与“选择卡组”是用户直接操作的入口，也是两侧唯一的放弃确认点：
            // 对端（卡组编辑页）现在静默跟随本侧切换，不再重复弹同一句（gframe 系统字符串 1356）
            showConfirmDialog(activity.getString(R.string.deck_discard_switch_tip), this::doTerminate);
        } else {
            doTerminate();
        }
    }

    protected void doTerminate() {
        saveLastCategoryAndDeck();
        if (listener != null) listener.onExitEditor();
    }
    protected void bindViews(View root) {
        btnShuffle = activity.findViewById(R.id.btn_deck_shuffle);
        btnSort = activity.findViewById(R.id.btn_deck_sort);
        btnClear = activity.findViewById(R.id.btn_deck_clear);
        btnDelete = activity.findViewById(R.id.btn_deck_delete);
        btnExit = activity.findViewById(R.id.btn_deck_exit);
        tvMainCountNum = root.findViewById(R.id.tv_main_count_num);
        tvExtraCountNum = root.findViewById(R.id.tv_extra_count_num);
        tvSideCountNum = root.findViewById(R.id.tv_side_count_num);
        llGenesysScoreboard = root.findViewById(R.id.ll_genesys_scoreboard);
        tvCreditLimit = root.findViewById(R.id.tv_credit_limit);
        tvCreditCount = root.findViewById(R.id.tv_credit_count);
        tvCreditRemain = root.findViewById(R.id.tv_credit_remain);
        tvMainMonsterCount = root.findViewById(R.id.tv_main_monster_count);
        tvMainSpellCount = root.findViewById(R.id.tv_main_spell_count);
        tvMainTrapCount = root.findViewById(R.id.tv_main_trap_count);
        tvExtraFusionCount = root.findViewById(R.id.tv_extra_fusion_count);
        tvExtraSynchroCount = root.findViewById(R.id.tv_extra_synchro_count);
        tvExtraXyzCount = root.findViewById(R.id.tv_extra_xyz_count);
        tvExtraLinkCount = root.findViewById(R.id.tv_extra_link_count);
        tvSideMonsterCount = root.findViewById(R.id.tv_side_monster_count);
        tvSideSpellCount = root.findViewById(R.id.tv_side_spell_count);
        tvSideTrapCount = root.findViewById(R.id.tv_side_trap_count);
        tvLabelDeck = root.findViewById(R.id.tv_label_deck);
        tvLabelType = root.findViewById(R.id.tv_label_type);
        tvLabelAttribute = root.findViewById(R.id.tv_label_attribute);
        tvLabelRace = root.findViewById(R.id.tv_label_race);
        tvLabelStar = root.findViewById(R.id.tv_label_star);
        tvLabelScale = root.findViewById(R.id.tv_label_scale);
        tvLabelLimit = root.findViewById(R.id.tv_label_limit);
        tvLabelAttack = root.findViewById(R.id.tv_label_attack);
        tvLabelDefense = root.findViewById(R.id.tv_label_defense);
        tvLabelKeyword = root.findViewById(R.id.tv_label_keyword);
        tvLabelMainDeck = root.findViewById(R.id.tv_label_main_deck);
        tvLabelExtraDeck = root.findViewById(R.id.tv_label_extra_deck);
        tvLabelSideDeck = root.findViewById(R.id.tv_label_side_deck);
        cgvMain = root.findViewById(R.id.cgv_deck_main);
        cgvExtra = root.findViewById(R.id.cgv_deck_extra);
        cgvSide = root.findViewById(R.id.cgv_deck_side);
        layoutExtraStats = root.findViewById(R.id.layout_extra_stats);
        layoutSideStats = root.findViewById(R.id.layout_side_stats);
        layoutDeckInfoPanel = root.findViewById(R.id.layout_deck_info_panel);
        layoutFilterPanel = root.findViewById(R.id.layout_filter_panel);
        llSideController = root.findViewById(R.id.ll_side_controller);
        layoutDeckRightPanel = root.findViewById(R.id.layout_deck_right_panel);
        // 竖屏搜索结果抽屉（layout-port 专有；横屏 XML 无这些 id，findViewById 为 null，抽屉逻辑空转）
        layoutSearchDrawer = root.findViewById(R.id.layout_deck_search_drawer);
        searchDrawerScrim = root.findViewById(R.id.view_deck_search_drawer_scrim);
        btnSearchDrawerToggle = activity.findViewById(R.id.btn_deck_search_drawer);
        ivMainMonsterType = root.findViewById(R.id.iv_main_monster_type);
        ivMainSpellType = root.findViewById(R.id.iv_main_spell_type);
        ivMainTrapType = root.findViewById(R.id.iv_main_trap_type);
        ivExtraFusionType = root.findViewById(R.id.iv_extra_fusion_type);
        ivExtraSynchroType = root.findViewById(R.id.iv_extra_synchro_type);
        ivExtraXyzType = root.findViewById(R.id.iv_extra_xyz_type);
        ivExtraLinkType = root.findViewById(R.id.iv_extra_link_type);
        ivSideMonsterType = root.findViewById(R.id.iv_side_monster_type);
        ivSideSpellType = root.findViewById(R.id.iv_side_spell_type);
        ivSideTrapType = root.findViewById(R.id.iv_side_trap_type);
        btnDeckManager = root.findViewById(R.id.btn_deck_manager);
        etDeckName = root.findViewById(R.id.et_deck_name);
        btnSave = root.findViewById(R.id.btn_deck_save);
        btnSaveAs = root.findViewById(R.id.btn_deck_save_as);
        btnSideFinish = root.findViewById(R.id.btn_side_finish);
        btnSideShuffle = root.findViewById(R.id.btn_side_shuffle);
        btnSideSort = root.findViewById(R.id.btn_side_sort);
        btnSideReset = root.findViewById(R.id.btn_side_reset);
        // 侧边按钮列在横屏是 layout_deck_editor 顶层水平行的首列、竖屏是根末尾悬浮 include，
        // 统一经 activity 全树查找，不依赖 rootView 当前的层级位置（每个方向运行时只有一份副本）
        btnDeckSettings = activity.findViewById(R.id.btn_deck_settings);
        btnDeckSound = activity.findViewById(R.id.btn_deck_sound);
        btnDeckOpeningHand = activity.findViewById(R.id.btn_deck_opening_hand);
    }
    protected void setupLabels() {
        if (btnSideFinish != null) {
            btnSideFinish.setOnClickListener(v -> {
                if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
                sideFinish();
            });
        }
        if (btnSideShuffle != null) {
            btnSideShuffle.setOnClickListener(v -> {
                if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.SHUFFLE);
                shuffleDeck();
            });
        }
        if (btnSideSort != null) {
            btnSideSort.setOnClickListener(v -> {
                if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
                sortDeck();
            });
        }
        if (btnSideReset != null) {
            btnSideReset.setOnClickListener(v -> {
                if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
                sideReset();
            });
        }
        setSystemLabel(tvLabelDeck, 1300, "卡组:");
        setSystemLabel(tvLabelType, 1311, "种类:");
        setSystemLabel(tvLabelAttribute, 1319, "属性:");
        setSystemLabel(tvLabelRace, 1321, "种族:");
        setSystemLabel(tvLabelStar, 1324, "星数:");
        setSystemLabel(tvLabelScale, 1336, "刻度:");
        setSystemLabel(tvLabelLimit, 1315, "禁限:");
        setSystemLabel(tvLabelAttack, 1322, "攻击:");
        setSystemLabel(tvLabelDefense, 1323, "守备:");
        setSystemLabel(tvLabelKeyword, 1325, "关键字:");
        setSystemLabel(tvLabelMainDeck, 1330, "主卡组:");
        setSystemLabel(tvLabelExtraDeck, 1331, "额外卡组:");
        setSystemLabel(tvLabelSideDeck, 1332, "副卡组:");
    }

    protected void setSystemLabel(TextView tv, int index, String def) {
        if (tv != null) tv.setText(mStringManager.getSystemString(index, def));
    }
    protected void setupRecyclerViews() {
        mLimitList = isBanListActive()
                ? (AppsSettings.get().getGenesysMode() == 1
                   ? cardLoader.getGenesysLimitList() : cardLoader.getLimitList())
                : null;
        mImageTop = new ImageTop(activity);
        mCardTypeImage = new CardTypeImage(activity);
        if (mCardTypeImage != null) {
            setBitmapIfNotNull(ivMainMonsterType, mCardTypeImage.monster);
            setBitmapIfNotNull(ivMainSpellType, mCardTypeImage.spell);
            setBitmapIfNotNull(ivMainTrapType, mCardTypeImage.trap);
            setBitmapIfNotNull(ivExtraFusionType, mCardTypeImage.fusion);
            setBitmapIfNotNull(ivExtraSynchroType, mCardTypeImage.synchro);
            setBitmapIfNotNull(ivExtraXyzType, mCardTypeImage.xyz);
            setBitmapIfNotNull(ivExtraLinkType, mCardTypeImage.link);
            setBitmapIfNotNull(ivSideMonsterType, mCardTypeImage.monster);
            setBitmapIfNotNull(ivSideSpellType, mCardTypeImage.spell);
            setBitmapIfNotNull(ivSideTrapType, mCardTypeImage.trap);
        }
        cgvMain.setImageLoader(imageLoader);
        // line_max_count 取换侧可容纳上限（见 SIDE_DISPLAY_MAIN_COLS/EXTRA_COLS 注释），
        // 否则 isSiding 临时超限时第 61 张 / 第 16 张因 getMaxCardCount 截断不显示
        cgvMain.setLineLimit(4, 10, SIDE_DISPLAY_MAIN_COLS);
        cgvExtra.setImageLoader(imageLoader);
        cgvExtra.setLineLimit(1, 10, SIDE_DISPLAY_EXTRA_COLS);
        cgvSide.setImageLoader(imageLoader);
        cgvSide.setLineLimit(1, 10, SIDE_DISPLAY_EXTRA_COLS);
        gridLayout.requestUpdate();
        cardSearcherManager.setLimitList(mLimitList);
    }

    protected void setBitmapIfNotNull(ImageView iv, Bitmap bm) {
        if (iv != null) iv.setImageBitmap(bm);
    }

    /**
     * 网格卡面尺寸计算与卡包展示模式版面（实现已拆至 {@link DeckGridLayoutApplier}）
     */
    void applyPackMode(boolean packMode) {
        gridLayout.applyPackMode(packMode);
    }
    protected void setupButtons() {
        if (btnSave != null) btnSave.setText(mStringManager.getSystemString(1302, "保存"));
        if (btnSaveAs != null) btnSaveAs.setText(mStringManager.getSystemString(1303, "另存"));
        // 卡组操作按钮文字复用 gframe 既有系统字符串（对齐 game.cpp wDeckEdit 各按钮）：
        // 洗牌(打乱) 1307 / 排序 1305 / 清空 1304 / 删除 1308 / 退出编辑 1306
        // （btnDeckManager 文本由 updateDeckManagerButtonText 动态维护，缺省用 1460 卡组管理）
        if (btnShuffle != null) btnShuffle.setText(mStringManager.getSystemString(1307, "打乱"));
        if (btnSort != null) btnSort.setText(mStringManager.getSystemString(1305, "排序"));
        if (btnClear != null) btnClear.setText(mStringManager.getSystemString(1304, "清空"));
        if (btnDelete != null) btnDelete.setText(mStringManager.getSystemString(1308, "删除"));
        if (btnExit != null) btnExit.setText(mStringManager.getSystemString(1306, "退出编辑"));
        setClickListener(btnExit, v -> terminate());
        setClickListener(btnShuffle, v -> {
            if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.SHUFFLE);
            shuffleDeck();
        });
        setClickListener(btnSort, v -> {
            if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
            sortDeck();
        });
        setClickListener(btnClear, v -> clearDeck());
        setClickListener(btnDelete, v -> deleteDeck());
        setClickListener(btnSave, v -> {
            if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
            saveDeck();
        });
        setClickListener(btnSaveAs, v -> {
            if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
            saveDeckAs();
        });
        setupDeckSideButtons();
    }

    /** 卡组编辑侧边按钮列（layout_deck_side_buttons）：设置直开设置对话框、
     *  音乐开关走与决斗场同款 toggleSoundMute 链路；图标与决斗场侧边按钮列同源纹理
     *  （tSettings/tPlay/tMute，对齐 CardDetailPanel.bindSideButtonIcons），纹理缺失保留 XML 默认图兜底 */
    protected void setupDeckSideButtons() {
        if (btnDeckSettings != null) {
            Bitmap bmp = TextureLoader.get().getSettingsTexture();
            if (bmp != null) btnDeckSettings.setImageBitmap(bmp);
            btnDeckSettings.setOnClickListener(v ->
                    ((YGOProActivity) activity).showSettingsDialog());
        }
        if (btnDeckSound != null) {
            btnDeckSound.setOnClickListener(v -> {
                ((YGOProActivity) activity).toggleSoundMute();
                updateDeckSoundIcon();
            });
            updateDeckSoundIcon();
        }
        if (btnDeckOpeningHand != null) {
            btnDeckOpeningHand.setOnClickListener(v -> onDeckOpeningHandClicked());
            refreshOpeningHandButton();
        }
    }

    /** 刷新侧边起手按钮：多选且至少勾选 1 张主卡组卡时切 bot.png 与「指定起手」说明，否则恢复默认 */
    void refreshOpeningHandButton() {
        if (btnDeckOpeningHand == null) return;
        boolean specified = batchSelection != null
                && !batchSelection.getMainCheckedInOrder().isEmpty();
        btnDeckOpeningHand.setImageResource(specified ? R.drawable.bot : R.drawable.ic_related);
        btnDeckOpeningHand.setContentDescription(activity.getString(
                specified ? R.string.specified_opening_hand : R.string.random_opening_hand));
        ImageViewCompat.setImageTintList(btnDeckOpeningHand, ColorStateList.valueOf(
                ContextCompat.getColor(activity,
                        specified ? R.color.yellow : R.color.holo_blue_bright)));
    }

    private void onDeckOpeningHandClicked() {
        if (batchSelection != null && batchSelection.isBatchMode()) {
            List<Card> pickedMain = batchSelection.getMainCheckedInOrder();
            if (!pickedMain.isEmpty()) {
                startOpeningHandBotTest(new ArrayList<>(pickedMain), pickedMain.size());
                return;
            }
        }
        showOpeningHandDialog();
    }

    /**
     * 随机起手（对局内版）：从当前编辑卡组的主卡组随机抽 5 张预览，点卡弹决斗内卡片详情。
     * 对局已在进行，弹窗默认不提供人机测试（弹窗只保留重抽）；只读/卡包展示不可用（见 refreshReadonly）。
     */
    protected void showOpeningHandDialog() {
        if (currentDeck == null || currentDeck.getMainCards().size() < 5) {
            YGOUtil.show(R.string.opening_hand_too_few);
            return;
        }
        if (openingHandDialog != null && openingHandDialog.isShowing()) return;
        if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
        openingHandDialog = new DeckOpeningHandDialog(activity, currentDeck.getMainCards(), imageLoader,
                new DeckOpeningHandDialog.Listener() {
                    @Override
                    public void onShowCardDetail(List<Card> visibleCards, int position) {
                        if (position >= 0 && position < visibleCards.size()) {
                            showCardInfo(visibleCards.get(position));
                        }
                    }

                    @Override
                    public void onBotTest(List<Card> pickedCards) {
                        startOpeningHandBotTest(pickedCards);
                    }
                });
        openingHandDialog.show();
    }

    /**
     * 对局内“人机测试”：把当前 5/6 张移到主卡组最开头并保存，随后结束当前对局，
     * 以不洗牌/不检查卡组/悠悠锁剪刀的参数在同一界面重开一局（与卡组编辑页一键人机同参数）。
     */
    private void startOpeningHandBotTest(List<Card> pickedCards) {
        startOpeningHandBotTest(pickedCards, 5);
    }

    /** 对局内指定起手/人机测试共用：startHand 为本局初始起手张数（随机人机测试固定 5） */
    private void startOpeningHandBotTest(List<Card> pickedCards, int startHand) {
        if (isReadonly || isPackMode) return;
        if (currentDeckFilePath == null || currentDeckFilePath.isEmpty()) {
            // 无卡组文件：现有保存入口会提示“请先选择或另存卡组”
            saveDeck();
            return;
        }
        OpeningHandBotDuel.moveSelectedToTop(currentDeck, pickedCards);
        isModified = true;
        notifyDeckChanged();
        // 复用现有保存（落盘 + 已登录时同步云端）；失败时 isModified 仍为真，保持当前对局不动
        saveDeck();
        if (isModified) return;
        if (!(activity instanceof YGOProActivity)) return;
        AppsSettings.get().setLastDeckPath(currentDeckFilePath);
        dismissOpeningHandDialog();
        ((YGOProActivity) activity).restartAsOpeningHandBotDuel(
                OpeningHandBotDuel.findYouyouBotCommand(), currentDeckFilePath, startHand);
    }

    /** 退出卡组编辑/换侧时收掉仍在显示的模拟起手弹窗（独立窗体，不随编辑器布局自动收起） */
    public void dismissOpeningHandDialog() {
        if (openingHandDialog != null) {
            openingHandDialog.dismiss();
        }
    }

    /** 音乐按钮图标随 chkEnableSound/chkEnableMusic（与 CardDetailPanel imgVol 同语义）；
     *  设置对话框在卡组编辑中修改声音开关后也需刷新（GameSettingsApplier.apply 回调本方法） */
    public void updateDeckSoundIcon() {
        if (btnDeckSound == null) return;
        boolean soundOn = AppsSettings.get().getIntSettings("chkEnableSound", 1) == 1
                || AppsSettings.get().getIntSettings("chkEnableMusic", 1) == 1;
        Bitmap bmp = soundOn ? TextureLoader.get().getPlayTexture() : TextureLoader.get().getMuteTexture();
        if (bmp != null) btnDeckSound.setImageBitmap(bmp);
    }

    protected void setClickListener(Button btn, View.OnClickListener l) {
        if (btn != null) btn.setOnClickListener(l);
    }
    protected void setupDeckSelectorDialog() {
        deckSelectorDialog = new DeckSelectorDialog(activity);
        deckSelectorDialog.setIncludePackCategory(true);
        deckSelectorDialog.setOnDeckSelectedListener(new DeckSelectorDialog.OnDeckSelectedListener() {
            @Override
            public void onDeckSelected(String p, String n, String c) {
                applySelectedDeck(p, n, c);
            }

            @Override
            public void onDeckItemClicked(String p, String n, String c) {
                applySelectedDeck(p, n, c);
            }

            @Override
            public void onCancelled() {
            }
        });
        if (btnDeckManager != null) {
            // 再次点击"选择卡组/卡组管理"按钮收起已展开的卡组选择窗（切换式交互，
            // 与 PlayerWaitingDialog 的 btnPwDeckSelect 行为一致）
            btnDeckManager.setOnClickListener(v -> {
                if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
                if (deckSelectorDialog == null) return;
                if (deckSelectorDialog.isShowing()) {
                    deckSelectorDialog.dismiss();
                    return;
                }
                if (isModified && !isReadonly) {
                    showConfirmDialog(activity.getString(R.string.deck_discard_switch_tip),
                            () -> {
                                if (deckSelectorDialog != null)
                                    deckSelectorDialog.show(btnDeckManager);
                            });
                } else {
                    deckSelectorDialog.show(btnDeckManager);
                }
            });
        }
    }
    // === 对应 duelclient.cpp: STOC_CHANGE_SIDE 进入副卡组替换模式 ===
    /** Solo match 换 side：按席位卡组文件路径载入该副卡组到编辑器，
     *  供 {@code EngineCallbackDelegate} 在 SIDING 时先载入再 enterSideMode。路径为空则不动。
     *  <p>
     *  载入全程标为换 side 会话（本方法先于 enterSideMode，那之后由 isSiding 接棒）：这次载入
     *  既不 bindDeck 换户、也不把读盘内容写成快照，否则换 side 一起手就把卡组编辑页那份卡组的
     *  修改历史清零，或把页上的未保存修改采纳成换侧起点（换侧结果只提交给本局，不入卡组修改历史）。*/
    public void loadDeckForSideSwap(String deckPath) {
        if (deckPath == null || deckPath.isEmpty()) return;
        if (historyPanel != null) historyPanel.setSideSwapLoading(true);
        try {
            // 同步路径元信息：换侧界面的“重置”键与标题按当前席位卡组显示，不能停留在上一份卡组
            currentDeckFilePath = deckPath;
            currentDeckName = DeckUtil.ydkDisplayName(deckPath);
            currentDeckCategoryName = DeckUtil.getDeckTypeName(deckPath);
            loadDeckFromPath(deckPath);
            updateDeckManagerButtonText();
        } finally {
            if (historyPanel != null) historyPanel.setSideSwapLoading(false);
        }
    }

    /**
     * 换 side：按“本场对局卡组快照”（主/额外/副卡码）重建编辑器内容，不读盘。
     * <p>
     * 第 2/3 局之间磁盘 ydk 仍是原始卡组，而当前对局卡组是上一局换侧提交的结果（换侧只提交
     * 给本局、不落盘），从磁盘重读会让玩家在错误的卡组上换备卡，提交后服务端按各区张数与
     * 开局卡组比对而回 ERRMSG_SIDEERROR。{@code deckPath} 仅用于同步路径元信息（可为空）。
     *
     * @return 卡码全部能解析并载入时为 true；任一卡缺失（本地卡库与提交时不一致）返回 false，
     *         由调用方回退到磁盘路径载入
     */
    public boolean loadDeckForSideSwap(List<Integer> mainCodes, List<Integer> extraCodes, List<Integer> sideCodes, String deckPath) {
        DeckInfo loaded = buildDeckInfoFromCodes(mainCodes, extraCodes, sideCodes);
        if (loaded == null) return false;
        if (historyPanel != null) historyPanel.setSideSwapLoading(true);
        try {
            currentDeck.update(loaded);
            currentDeck.source = (deckPath == null || deckPath.isEmpty()) ? null : new File(deckPath);
            isModified = false;
            if (deckPath != null && !deckPath.isEmpty()) {
                currentDeckFilePath = deckPath;
                currentDeckName = DeckUtil.ydkDisplayName(deckPath);
                currentDeckCategoryName = DeckUtil.getDeckTypeName(deckPath);
                updateDeckManagerButtonText();
            }
            boolean packMode = deckPath != null && !deckPath.isEmpty() && DeckHistory.isPackDeck(deckPath);
            if (isPackMode != packMode) {
                gridLayout.applyPackMode(packMode);
            } else {
                notifyDeckChanged();
            }
            refreshReadonly();
            return true;
        } finally {
            if (historyPanel != null) historyPanel.setSideSwapLoading(false);
        }
    }

    /** 把三区卡码解析为 DeckInfo（卡库缺卡或超出各区上限时返回 null） */
    private DeckInfo buildDeckInfoFromCodes(List<Integer> mainCodes, List<Integer> extraCodes, List<Integer> sideCodes) {
        if (mainCodes == null || mainCodes.isEmpty()) return null;
        List<Integer> all = new ArrayList<>();
        all.addAll(mainCodes);
        if (extraCodes != null) all.addAll(extraCodes);
        if (sideCodes != null) all.addAll(sideCodes);
        SparseArray<Card> cards = cardLoader.readCards(all, true);
        if (cards == null) return null;
        DeckInfo loaded = new DeckInfo();
        for (Integer code : mainCodes) {
            Card c = code == null ? null : cards.get(code);
            if (c == null || !loaded.addMainCards(c)) return null;
        }
        if (extraCodes != null) {
            for (Integer code : extraCodes) {
                Card c = code == null ? null : cards.get(code);
                if (c == null || !loaded.addExtraCards(c)) return null;
            }
        }
        if (sideCodes != null) {
            for (Integer code : sideCodes) {
                Card c = code == null ? null : cards.get(code);
                if (c == null || !loaded.addSideCards(c)) return null;
            }
        }
        return loaded;
    }

    /** 换 side 编辑器重新显示前调用：括号内不采纳共享历史内容（卡组编辑页的未保存修改），
     *  否则换侧一起手编辑器就被刷成另一份内容；enterSideMode 置上 isSiding 后由其接棒 */
    public void beginSideSwapSession() {
        if (historyPanel != null) historyPanel.setSideSwapLoading(true);
    }

    /** 换 side 兜底：快照/席位路径都不可用且编辑器尚无卡组时退回“上次卡组”，避免空网格无法编辑 */
    public void ensureSidingDeckLoaded() {
        if (currentDeck != null && (currentDeck.getMainCount() > 0
                || currentDeck.getExtraCount() > 0 || currentDeck.getSideCount() > 0)) {
            return;
        }
        loadLastDeck();
    }

    /**
     * 换侧重置：对齐 deck_con.cpp BUTTON_SIDE_RELOAD（`load_current_deck` 按当前选中的分类/卡组
     * 重新读盘），重置回到该卡组最初保存的配置；第 2/3 局之间不能停在本次换 side 的内存起点上，
     * 那份起点是上一局换侧的结果，玩家按“重置”要拿回的是盘上那份原始卡组。
     * 卡组已从盘上消失/路径为空（快照卡组、卡包引用不可读）时才退回本次换 side 起点快照，
     * 保证网格不会被重置成空的。各区张数不因此改变（换侧提交本就要求三区张数与起点一致），
     * 完成按钮的张数闸门仍按 enterSideMode 的 pre*Count 判定。
     */
    public void sideReset() {
        if (isSiding && currentDeckFilePath != null && !currentDeckFilePath.isEmpty()
                && DeckUtil.ydkExists(currentDeckFilePath)) {
            //经换侧载入入口重读：同步路径/分类/卡组名元信息，并把这段载入排除在共享卡组历史之外
            loadDeckForSideSwap(currentDeckFilePath);
            //换侧必须可编辑：目录只读属性（人机卡组/卡包）不得把网格置回只读，与 enterSideMode 同口径
            //先按 isReadonly=false 刷按钮态，再重建一次网格——读盘那轮的触摸监听是按只读态挂的
            isReadonly = false;
            refreshReadonly();
            notifyDeckChanged();
            return;
        }
        if (isSiding && !sidingBaseMain.isEmpty()) {
            DeckInfo base = buildDeckInfoFromCodes(sidingBaseMain, sidingBaseExtra, sidingBaseSide);
            if (base != null) {
                currentDeck.update(base);
                isModified = false;
                notifyDeckChanged();
            }
        }
    }

    /** 当前是否处于换 side 编辑态（供 applySidingScreen 识别重复的 SIDING 派发） */
    public boolean isSidingMode() {
        return isSiding;
    }

    /** 当前席位是否已点过“完成”（提交闸门状态：区分“换侧界面已打开待编辑”与“已提交待下一席位”） */
    public boolean isSideSubmitting() {
        return sideSubmitting;
    }

    // 换侧期间的每次增删拖拽都不写卡组修改历史（见 DeckEditorHistoryPanel#isSidingSession），
    // 换侧结果只经 onSideDeckFinished 提交给本局，故 refreshReadonly 里两键也随会话态熄灭。
    public void enterSideMode() {
        isSiding = true;
        isReadonly = false;
        sideSubmitting = false;
        preMainCount = currentDeck.mainCards.size();
        preExtraCount = currentDeck.extraCards.size();
        preSideCount = currentDeck.sideCards.size();
        // 换侧起点快照：提交张数闸门与“重置”键在盘上卡组不可读时的兜底（重置主路径按 C++
        // BUTTON_SIDE_RELOAD 重新读盘，见 sideReset），本局各区张数即取自这份内容
        sidingBaseMain.clear();
        sidingBaseExtra.clear();
        sidingBaseSide.clear();
        for (Card c : currentDeck.mainCards) sidingBaseMain.add(c.Code);
        for (Card c : currentDeck.extraCards) sidingBaseExtra.add(c.Code);
        for (Card c : currentDeck.sideCards) sidingBaseSide.add(c.Code);
        // 换侧会话由 isSiding 接棒：结束“席位卡组载入期”免采纳共享历史内容的括号
        if (historyPanel != null) historyPanel.setSideSwapLoading(false);
        refreshReadonly();
        applySidingScreenState();
        // 换侧必须可编辑：载入时可能带着只读态（如人机卡组目录）把网格触摸监听置成只读，
        // 此处按 isReadonly=false 重建一次网格（isSiding 已置位，不会写卡组历史）
        notifyDeckChanged();
    }

    /**
     * 副卡组替换态统一施加界面显隐（enterSideMode 与旋转重绑 rebindAfterRotation 共用，
     * 保证切换方向后仍符合换侧态）：
     * - 隐藏卡组信息面板与筛选面板、显示副卡组控制行（完成/打乱/排序/重置）；
     * - 搜索结果面板：竖屏隐藏整个右缘抽屉（含把手，卡组区本就占满全宽），
     *   横屏保持 INVISIBLE 占位；
     * - 卡详面板的卡组控制按钮（退出编辑/打乱/排序/清空/删除）以 INVISIBLE 暂时收起。
     */
    protected void applySidingScreenState() {
        if (layoutDeckInfoPanel != null) layoutDeckInfoPanel.setVisibility(View.GONE);
        if (layoutFilterPanel != null) layoutFilterPanel.setVisibility(View.GONE);
        if (llSideController != null) llSideController.setVisibility(View.VISIBLE);
        if (layoutSearchDrawer != null) {
            // 竖屏：搜索结果抽屉整体收起；卡组网格本就占满全宽
            layoutSearchDrawer.setVisibility(View.GONE);
            if (searchDrawerScrim != null) searchDrawerScrim.setVisibility(View.GONE);
        } else if (layoutDeckRightPanel != null) {
            // 横屏：右侧搜索结果仍为分栏布局，保持 INVISIBLE 占位
            layoutDeckRightPanel.setVisibility(View.INVISIBLE);
        }
        if (cardDetailPanel != null) cardDetailPanel.hideDeckControl();
        // 用户规格：换副卡组中不显示卡详多语言 tab（仅普通编辑卡组显示）
        if (cardDetailPanel != null) cardDetailPanel.setCardLangTabsEnabled(false);
        // 换侧把右侧搜索结果面板收起/隐藏改变了网格几何：按新实测重算卡面尺寸，
        // 否则沿用换侧前窄网格算出的小尺寸（竖屏表现为卡组区整片偏小）
        if (gridLayout != null) gridLayout.requestUpdate();
    }

    // === 竖屏搜索结果抽屉（layout-port 专用；横屏 layoutSearchDrawer 为 null，全部空转） ===

    /** 抽屉宽度占屏宽比例：展开时覆盖在卡组区右侧，不再与卡组分列挤压卡面 */
    private static final float SEARCH_DRAWER_WIDTH_RATIO = 0.58f;
    /** 抽屉滑入/滑出时长 */
    private static final long SEARCH_DRAWER_ANIM_MS = 180L;

    /**
     * 竖屏搜索结果抽屉初始化：结果面板宽度按屏宽比例定值（XML 占位 0dp）；底部按钮行最右侧
     * 的 listicon 开关点击展开/收起；展开时铺上外点遮罩（点抽屉外区域立刻收起）。默认收起，
     * 卡组网格主区域因此占满全宽（卡面尺寸由 {@link DeckGridLayoutApplier#requestUpdate} 按实测重算而放大）。
     * 横屏无抽屉容器，本方法直接返回，布局与行为与旧版完全一致。
     */
    protected void setupSearchDrawer() {
        if (layoutSearchDrawer == null || layoutDeckRightPanel == null) return;
        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int panelW = Math.max(1, Math.round(screenW * SEARCH_DRAWER_WIDTH_RATIO));
        ViewGroup.LayoutParams lp = layoutDeckRightPanel.getLayoutParams();
        if (lp != null && lp.width != panelW) {
            lp.width = panelW;
            layoutDeckRightPanel.setLayoutParams(lp);
        }
        if (btnSearchDrawerToggle != null) {
            btnSearchDrawerToggle.setOnClickListener(v -> {
                if (soundManager != null) soundManager.playSoundEffect(SoundManager.SFX.BUTTON);
                setSearchDrawerOpen(!searchDrawerOpen, true);
            });
        }
        if (searchDrawerScrim != null) {
            searchDrawerScrim.setOnClickListener(v -> setSearchDrawerOpen(false, true));
        }
        applySearchDrawerTranslation(false);
    }

    /** 抽屉展开/收起：animate=false 用于重绑/换侧恢复时按现态静默落位 */
    protected void setSearchDrawerOpen(boolean open, boolean animate) {
        searchDrawerOpen = open;
        applySearchDrawerTranslation(animate);
    }

    /**
     * 把抽屉整体平移到展开/收起位：收起位 = 面板宽度（面板完全滑出屏外不可见）；
     * 展开位 = 0。外点遮罩随展开态同帧显隐：展开即可点外收起，收起时立即放行卡组区点击。
     */
    private void applySearchDrawerTranslation(boolean animate) {
        if (layoutSearchDrawer == null || layoutDeckRightPanel == null) return;
        ViewGroup.LayoutParams lp = layoutDeckRightPanel.getLayoutParams();
        int panelW = lp != null ? lp.width : 0;
        if (panelW <= 0) return;
        if (layoutSearchDrawer.getVisibility() != View.VISIBLE) {
            layoutSearchDrawer.setVisibility(View.VISIBLE);
        }
        if (searchDrawerScrim != null) {
            searchDrawerScrim.setVisibility(searchDrawerOpen ? View.VISIBLE : View.GONE);
        }
        float target = searchDrawerOpen ? 0f : panelW;
        if (animate) {
            layoutSearchDrawer.animate().translationX(target)
                    .setDuration(SEARCH_DRAWER_ANIM_MS).start();
        } else {
            layoutSearchDrawer.animate().cancel();
            layoutSearchDrawer.setTranslationX(target);
        }
    }

    /** 竖屏发起搜索（点搜索/点关键词/关联卡列表）时自动滑出结果抽屉；横屏无抽屉时空转 */
    protected void openSearchDrawerOnSearch() {
        if (layoutSearchDrawer == null) return;
        if (!searchDrawerOpen) setSearchDrawerOpen(true, true);
    }

    /** 从搜索结果列表起拖时自动收起抽屉（用户规格：拖卡到卡组区前让卡组区整个露出来作为落点） */
    protected void closeSearchDrawerForDrag() {
        if (layoutSearchDrawer == null || !searchDrawerOpen) return;
        setSearchDrawerOpen(false, true);
    }

    //副卡组替换完成/取消后退出副卡组模式
    public void exitSideMode() {
        // 无论是否在换侧态，都结束“席位卡组载入期”括号（幂等）：载入中途异常/提前退出时
        // 不得让下次编辑一直误以为还在换侧而不落卡组修改历史
        if (historyPanel != null) historyPanel.setSideSwapLoading(false);
        // 幂等：除了换侧提交完成，编辑器关闭（DeckEditorViewHost.hide）也会调本方法收口换侧会话，
        // 未处于换侧态时（普通卡组编辑退出）无事可做，不得去改动布局显隐
        if (!isSiding) return;
        // 换侧结果只提交给本局、不是对 ydk 卡组的修改：复位 isSiding 前先封口——exitSideMode 里的
        // requestUpdate 与 hide 后的全局布局回调会延迟触发 notifyDeckChanged，而那时 isSiding
        // 已经复位，换侧内容就会被当成未保存修改写进共享历史，同步到卡组编辑页与决斗内常规
        // 编辑态（玩家决斗完还得手动把卡组调回去）。封口同时把编辑器内存退回共享历史里那份
        if (historyPanel != null) historyPanel.settleSidingSession();
        isSiding = false;
        sideSubmitting = false;
        // 换侧会话结束：会话期间被压住的 undo/redo 两键按现态重新点亮（编辑器仍可见时生效）
        if (historyPanel != null) historyPanel.refresh();
        if (layoutDeckInfoPanel != null) layoutDeckInfoPanel.setVisibility(View.VISIBLE);
        if (layoutFilterPanel != null) layoutFilterPanel.setVisibility(View.VISIBLE);
        if (llSideController != null) llSideController.setVisibility(View.GONE);
        if (layoutSearchDrawer != null) {
            // 竖屏抽屉：恢复显示并按当前展开态静默落位（不播动画，避免换侧收尾闪动）
            layoutSearchDrawer.setVisibility(View.VISIBLE);
            applySearchDrawerTranslation(false);
        } else if (layoutDeckRightPanel != null) {
            layoutDeckRightPanel.setVisibility(View.VISIBLE);
        }
        if (cardDetailPanel != null) cardDetailPanel.showDeckControl();
        // 换侧会话结束回到普通卡组编辑态：恢复卡详多语言 tab（随后若整页退出，
        // exitDeckEditorMode 会再置回隐藏）
        if (cardDetailPanel != null) cardDetailPanel.setCardLangTabsEnabled(true);
        // 与进入换侧同一口径：右侧搜索结果面板恢复后网格宽度变小，按新实测重算卡面尺寸
        if (gridLayout != null) gridLayout.requestUpdate();
    }
}
