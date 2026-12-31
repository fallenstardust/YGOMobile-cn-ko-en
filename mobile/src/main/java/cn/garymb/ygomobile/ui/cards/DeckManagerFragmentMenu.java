package cn.garymb.ygomobile.ui.cards;

import static android.content.Context.CLIPBOARD_SERVICE;
import static cn.garymb.ygomobile.Constants.YDK_FILE_EX;
import static cn.garymb.ygomobile.core.IrrlichtBridge.ACTION_SHARE_FILE;

import android.animation.ObjectAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RotateDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.util.SparseArray;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.appcompat.widget.AppCompatSpinner;
import androidx.core.content.ContextCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.FastScrollLinearLayoutManager;
import androidx.recyclerview.widget.ItemTouchHelperPlus;
import androidx.recyclerview.widget.OnItemDragListener;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.RecyclerViewItemListener;

import com.app.hubert.guide.NewbieGuide;
import com.app.hubert.guide.model.GuidePage;
import com.app.hubert.guide.model.HighLight;
import com.app.hubert.guide.model.HighlightOptions;
import com.feihua.dialogutils.util.DialogUtils;
import com.nightonke.boommenu.BoomButtons.BoomButton;
import com.nightonke.boommenu.BoomButtons.TextOutsideCircleButton;
import com.nightonke.boommenu.BoomMenuButton;
import com.ourygo.lib.duelassistant.util.DuelAssistantManagement;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.base.BaseFragemnt;
import cn.garymb.ygomobile.bean.Deck;
import cn.garymb.ygomobile.bean.DeckInfo;
import cn.garymb.ygomobile.bean.DeckType;
import cn.garymb.ygomobile.bean.events.CardInfoEvent;
import cn.garymb.ygomobile.bean.events.DeckDeleteEvent;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.CardLoader;
import cn.garymb.ygomobile.loader.CardSearchInfo;
import cn.garymb.ygomobile.ui.activities.BaseActivity;
import cn.garymb.ygomobile.ui.activities.WebActivity;
import cn.garymb.ygomobile.ui.adapters.CardListAdapter;
import cn.garymb.ygomobile.ui.adapters.SimpleSpinnerAdapter;
import cn.garymb.ygomobile.ui.cards.deck.DeckAdapater;
import cn.garymb.ygomobile.ui.cards.deck.DeckDragDropHelper;
import cn.garymb.ygomobile.ui.cards.deck.DeckItem;
import cn.garymb.ygomobile.ui.cards.deck.DeckItemTouchHelper;
import cn.garymb.ygomobile.ui.cards.deck.DeckItemType;
import cn.garymb.ygomobile.ui.cards.deck.DeckLayoutManager;
import cn.garymb.ygomobile.ui.cards.deck_square.DeckManageDialog;
import cn.garymb.ygomobile.ui.cards.deck_square.DeckSquareApiUtil;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.DownloadDeckResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginToken;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.MyOnlineDeckDetail;
import cn.garymb.ygomobile.ui.cards.deck.MyDeckItem;
import cn.garymb.ygomobile.ui.home.HomeActivity;
import cn.garymb.ygomobile.ui.mycard.mcchat.util.ImageUtil;
import cn.garymb.ygomobile.ui.plus.AOnGestureListener;
import cn.garymb.ygomobile.ui.plus.DefaultOnBoomListener;
import cn.garymb.ygomobile.ui.plus.DialogPlus;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.utils.BitmapUtil;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.ShareUtil;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.SharedStoragePaths;
import cn.garymb.ygomobile.utils.YGODeckDialogUtil;
import cn.garymb.ygomobile.utils.YGOUtil;
import cn.garymb.ygomobile.utils.glide.GlideCompat;
import ocgcore.CardManager;
import ocgcore.DataManager;
import ocgcore.PackManager;
import ocgcore.data.Card;
import ocgcore.data.LimitList;
import ocgcore.enums.LimitType;

/**
 * DeckManagerFragment 拆分继承链的菜单与卡组文件操作层。
 *
 * <p>承载 doMenu 菜单分发、卡组新建/重命名/删除/保存、分享、禁卡表应用、
 * ydk 文件枚举与备份恢复等功能集群。拆分仅为控制单类规模，
 * 所有方法实现与原文件逐行一致。</p>
 */
public abstract class DeckManagerFragmentMenu extends DeckManagerFragmentSearch {
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (doMenu(item.getItemId())) {
            return true;
        }
        return super.onOptionsItemSelected(item);

    }

    /**
     * 处理菜单项点击事件，根据传入的菜单ID执行对应的操作。
     *
     * @param menuId 菜单项ID，用于区分不同的菜单操作
     * @return 如果处理了该菜单项则返回true，否则返回false
     */
    public boolean doMenu(int menuId) {
        DialogPlus builder = new DialogPlus(getContext());
        switch (menuId) {
            case R.id.action_deck_backup_n_restore:
                // 存储权限不再在打开菜单时提前申请：真正点备份/还原时才申请；
                // 备份落点按能力选定（外部根仍可直写就留公共目录，否则进应用私有目录），
                // 所以不再要求存储权限——分区存储真生效时没有运行时权限能换来公共目录访问
                // 显示备份与恢复卡组的选择对话框
                builder.setTitle(R.string.question);
                builder.setMessage(R.string.deck_explain);
                builder.setMessageGravity(Gravity.CENTER_HORIZONTAL);
                builder.setLeftButtonText(R.string.deck_restore);
                builder.setRightButtonText(R.string.deck_back_up);
                builder.setRightButtonListener((dialog, which) -> {
                    dialog.dismiss();
                    mContext.runWithPermissions(this::doBackUpDeck, BaseActivity.sharedStoragePermissions(mContext)); // 权限就绪后执行卡组备份
                });
                builder.setLeftButtonListener((dialog, which) -> {
                    dialog.dismiss();
                    mContext.runWithPermissions(this::doRestoreDeck, BaseActivity.sharedStoragePermissions(mContext)); // 权限就绪后执行卡组恢复
                });
                builder.show();
                break;
            case R.id.action_search:
                // 弹出搜索条件对话框
                showSearch(true);
                break;
            case R.id.action_card_list:
                // 显示卡牌列表结果
                showResult(true);
                break;
            case R.id.action_share_deck:
                // 分享当前卡组
                if (mDeckAdapater.getYdkFile() == null) {
                    YGOUtil.show(R.string.unable_to_edit_empty_deck);
                    return true;
                }
                shareDeck();
                break;
            case R.id.action_save: {
                // 保存卡组逻辑：判断是否为预加载卡组（卡组广场下载的、或外部打开的ydk）并进行相应处理
                File curYdk = mDeckAdapater.getYdkFile();
                if (isPreLoadedDeck(curYdk)) {
                    // 预加载卡组只落在临时目录，需要经重命名对话框保存到deck根目录（未分类卡组）
                    inputDeckName(mPreLoadFile, null, true);
                } else {
                    if (curYdk == null) {
                        inputDeckName(null, null, true);
                    } else {
                        // 只读分类（人机/AI 与卡包展示、在线缓存）不得落盘改写，口径与本页加卡/拖拽/删除统一
                        if (!isDeckEditable()) {
                            YGOUtil.show(R.string.donot_edit_Deck);
                        } else {
                            save(curYdk, false); // 保存卡组文件
                            // 保存后同步在线备份：按 ydk 内 deckId 命中云端记录覆盖上传，
                            // ydk 没有 deckId 时按同名同分类认领，认不到才申请新 id（不再拿空 deckId 上传）
                            DeckSquareApiUtil.syncDeckIdentityChangeAsync(curYdk, curYdk.getAbsolutePath());
                        }
                    }
                }
            }
            break;
            case R.id.action_rename:
                // 重命名卡组
                if (mDeckAdapater.getYdkFile() == null) {
                    YGOUtil.show(R.string.unable_to_edit_empty_deck);
                    return true;
                }
                if (!isDeckEditable()) {
                    YGOUtil.show(R.string.donot_edit_Deck);
                } else {
                    inputDeckName(mDeckAdapater.getYdkFile(), mDeckAdapater.getYdkFile().getParent(), false);
                }
                break;
            case R.id.action_deck_new:
                // 新建卡组
                createDeck(null);
                break;
            case R.id.action_clear_deck: {
                // 清空当前卡组内容：只读分类（人机卡组/卡包展示）不受理，与决斗内编辑器 clearDeck 同口径
                if (blockEditIfReadonlyDeck()) {
                    return true;
                }
                builder.setTitle(R.string.question);
                builder.setMessage(R.string.question_clear_deck);
                builder.setMessageGravity(Gravity.CENTER_HORIZONTAL);
                builder.setLeftButtonListener((dlg, rs) -> {
                    mDeckAdapater.setDeck(new DeckInfo(), false);
                    mDeckAdapater.notifyDataSetChanged();
                    dlg.dismiss();
                });
                builder.show();
            }
            break;
            case R.id.action_delete_deck: {
                // 删除当前卡组
                if (mDeckAdapater.getYdkFile() == null) {
                    YGOUtil.show(R.string.unable_to_edit_empty_deck);
                    return true;
                }
                if (!isDeckEditable()) {
                    YGOUtil.show(R.string.donot_edit_Deck);
                } else {
                    builder.setTitle(R.string.question);
                    builder.setMessage(R.string.question_delete_deck);
                    builder.setMessageGravity(Gravity.CENTER_HORIZONTAL);
                    builder.setLeftButtonListener((dlg, rs) -> {
                        if (mDeckAdapater.getYdkFile() != null) {
                            // 记录被删除卡组所属分类目录，删除后据此定位该分类的第一个卡组
                            String categoryDir = mDeckAdapater.getYdkFile().getParent();

                            // 先删除在线卡组
                            List<DeckFile> deckFileList = new ArrayList<>();
                            deckFileList.add(new DeckFile(mDeckAdapater.getYdkFile()));
                            DeckSquareApiUtil.deleteDecks(deckFileList);

                            // 再删除本地文件
                            FileUtils.deleteFile(mDeckAdapater.getYdkFile());
                            YGOUtil.show(R.string.done);
                            dlg.dismiss();

                            // 优先加载被删除卡组所属分类的第一个卡组，保持分类一致；
                            // 若该分类已无卡组，则回退到全局第一个卡组
                            File file = getFirstYdkInCategory(categoryDir);
                            if (file == null) {
                                file = getFirstYdk();
                            }
                            if (file != null) {
                                // loadDeckFromFile 内部异步才更新“最后卡组路径”，这里先同步写入，
                                // 保证随后刷新对话框时能正确定位到该分类并高亮该卡组
                                mSettings.setLastDeckPath(file.getAbsolutePath());
                            }
                            loadDeckFromFile(file);
                            // 同步刷新卡组管理对话框的本地卡组列表
                            syncDeckManageDialog();
                        }
                    });
                    builder.show();
                }
            }
            break;
            case R.id.action_unsort:
                // 打乱卡组顺序：只读分类不受理（同样对齐编辑器的 shuffleDeck）
                if (blockEditIfReadonlyDeck()) {
                    return true;
                }
                mDeckAdapater.unSort();
                break;
            case R.id.action_sort:
                // 对卡组进行排序：只读分类不受理（同样对齐编辑器的 sortDeck）
                if (blockEditIfReadonlyDeck()) {
                    return true;
                }
                mDeckAdapater.sort();
                break;
            default:
                return false;
        }
        return true;
    }

    /**
     * 创建新的卡组文件
     *
     * @param savePath 新卡组文件的保存路径
     */
    protected void createDeck(String savePath) {
        final File old = mDeckAdapater.getYdkFile();
        DialogPlus builder = new DialogPlus(getContext());
        builder.setTitle(R.string.question);
        builder.setMessage(R.string.question_keep_cur_deck);
        builder.setMessageGravity(Gravity.CENTER_HORIZONTAL);

        // 设置左按钮监听器 - 选择保留当前卡组
        builder.setLeftButtonListener((dlg, rs) -> {
            dlg.dismiss();
            //复制当前卡组
            inputDeckName(old, savePath, true);
        });

        // 设置右按钮监听器 - 不保留当前卡组
        builder.setRightButtonListener((dlg, rs) -> {
            dlg.dismiss();
            setCurDeck(null, false);
            inputDeckName(null, savePath, true);
        });

        // 设置关闭监听器 - 当对话框关闭时的处理
        builder.setOnCloseLinster((dlg) -> {
            dlg.dismiss();
            setCurDeck(null, false);
            inputDeckName(null, savePath, true);
        });
        builder.show();
    }

    protected File getFirstYdk() {
        List<File> files = getYdkFiles();
        return files == null || files.size() == 0 ? null : files.get(0);
    }

    /**
     * 获取指定卡组分类目录下的第一个ydk卡组文件，其顺序与卡组管理对话框右列一致（DeckUtil.getDeckList，按名称排序）。
     *
     * @param categoryDir 卡组分类目录的绝对路径
     * @return 该分类下的第一个卡组文件，若该分类无卡组则返回null
     */
    protected File getFirstYdkInCategory(String categoryDir) {
        if (TextUtils.isEmpty(categoryDir)) {
            return null;
        }
        List<DeckFile> deckFiles = DeckUtil.getDeckList(categoryDir);
        if (deckFiles != null && !deckFiles.isEmpty()) {
            return deckFiles.get(0).getPathFile();
        }
        return null;
    }

    /**
     * 卡组新建/重命名/删除后，同步刷新卡组管理对话框中的本地卡组列表，使其与磁盘保持一致。
     * 若对话框当前不存在，则下次创建时会以最新数据构建，无需处理。
     */
    protected void syncDeckManageDialog() {
        if (!isAdded()) {
            return;
        }
        Fragment fragment = requireActivity().getSupportFragmentManager()
                .findFragmentByTag(DeckManageDialog.DIALOG_TAG);
        if (fragment instanceof DeckManageDialog) {
            ((DeckManageDialog) fragment).refreshLocalDeckList();
        }
    }

    protected void shareDeck() {
        builderShareLoading = new DialogPlus(getContext());
        builderShareLoading.showProgressBar();
        builderShareLoading.hideTitleBar();
        builderShareLoading.setMessage(R.string.Pre_share);
        builderShareLoading.show();

        //先排序
//        mDeckAdapater.sort();
        //保存
//        if (mPreLoadFile != null && mPreLoadFile == mDeckAdapater.getYdkFile()) {
//            //需要保存到deck文件夹
//            inputDeckName(mPreLoadFile, null, true);
//        } else {
//            if (mDeckAdapater.getYdkFile() == null) {
//                inputDeckName(null, null, true);
//            } else {
//                save(mDeckAdapater.getYdkFile());
//            }
//        }
//        //保存成功后重新加载卡组
//        File file = getSelectDeck(mDeckSpinner);
//        if (file != null) {
//            loadDeckFromFile(file);
//        }
        Deck deck = mDeckAdapater.toDeck(mDeckAdapater.getYdkFile());
        if (deck.getDeckCount() == 0) {
            builderShareLoading.dismiss();
            YGOUtil.show("卡组中没有卡片");
            return;
        }

        //延时半秒，使整体看起来更流畅
        new Handler().postDelayed(() -> shareDeck1(deck), 500);
    }

    protected void shareDeck1(Deck deck) {
        //开启绘图缓存
        mRecyclerView.setDrawingCacheEnabled(true);
        //这个方法可调可不调，因为在getDrawingCache()里会自动判断有没有缓存有没有准备好，
        //如果没有，会自动调用buildDrawingCache()
        mRecyclerView.buildDrawingCache();
        //获取绘图缓存 这里直接创建了一个新的bitmap
        //因为我们在最后需要释放缓存资源，会释放掉缓存中创建的bitmap对象
        Bitmap bitmap = BitmapUtil.drawBg4Bitmap(Color.parseColor("#e6f3fd"), Bitmap.createBitmap(mRecyclerView.getDrawingCache(), 0, 0, mRecyclerView.getMeasuredWidth(),
                mRecyclerView.getMeasuredHeight()));

        //清理绘图缓存，释放资源
        mRecyclerView.destroyDrawingCache();
//        shotRecyclerView(mRecyclerView)


        String deckName = deck.getName();
        int end = deckName.lastIndexOf(".");
        if (end != -1) {
            deckName = deckName.substring(0, end);
        }
        String savePath = new File(AppsSettings.get().getDeckSharePath(), deckName + ".jpg").getAbsolutePath();
        boolean saved = BitmapUtil.saveBitmap(bitmap, savePath, 50);
        builderShareLoading.dismiss();
        if (!saved) {
            YGOUtil.show(R.string.image_pick_failed);
            return;
        }
        DialogUtils du = DialogUtils.getdx(getContext());
        View viewDialog = du.dialogBottomSheet(R.layout.dialog_deck_share, true);
        ImageView iv_image = viewDialog.findViewById(R.id.iv_image);
        Button bt_image_share = viewDialog.findViewById(R.id.bt_image_share);
        Button bt_code_share = viewDialog.findViewById(R.id.bt_code_share);
        TextView tv_code = viewDialog.findViewById(R.id.et_code);
        tv_code.setText(deck.toUri().toString());
        ImageUtil.show(getContext(), savePath, iv_image, System.currentTimeMillis() + "");

        bt_code_share.setOnClickListener(v -> {
            du.dis();
            YGOUtil.copyMessage(getContext(), tv_code.getText().toString().trim());
            DuelAssistantManagement.getInstance().setLastMessage(tv_code.getText().toString().trim());
            YGOUtil.show(R.string.deck_text_copyed);
        });

        bt_image_share.setOnClickListener(v -> {
            du.dis();
            String category = mDeckAdapater.getYdkFile().getParent();
            String fname = deck.getName();
            Intent intent = new Intent(ACTION_SHARE_FILE);
            intent.addCategory(Intent.CATEGORY_DEFAULT);
            intent.putExtra(IrrlichtBridge.EXTRA_SHARE_TYPE, "ydk");
            if (TextUtils.equals(category, mSettings.getDeckDir())) {
                intent.putExtra(IrrlichtBridge.EXTRA_SHARE_FILE, fname);
            } else {
                String cname = DeckUtil.getDeckTypeName(mDeckAdapater.getYdkFile().getAbsolutePath());
                intent.putExtra(IrrlichtBridge.EXTRA_SHARE_FILE, cname + "/" + fname);
            }
            intent.setPackage(getActivity().getPackageName());
            try {
                startActivity(intent);
            } catch (Throwable e) {
                YGOUtil.show("dev error:not found activity." + e);
            }
        });


        //复制前关闭决斗助手


//        String label = TextUtils.isEmpty(deck.getName()) ? getString(R.string.share_deck) : deck.getName();
//        final String uriString = deck.toAppUri().toString();
//        final String httpUri = deck.toHttpUri().toString();
//        shareUrl(uriString, label);
    }

    protected void shareUrl(String uri, String label) {
        String url = getString(R.string.deck_share_head) + "  " + uri;
        ShareUtil.shareText(getContext(), getString(R.string.share_deck), url, null);
        ClipboardManager clipboardManager = (ClipboardManager) getContext().getSystemService(CLIPBOARD_SERVICE);
        if (Build.VERSION.SDK_INT > 19) {
            clipboardManager.setPrimaryClip(ClipData.newPlainText(label, uri));
        } else {
            clipboardManager.setText(uri);
        }
        YGOUtil.show(R.string.copy_to_clipbroad);
    }

    protected File getSelectDeck(Spinner spinner) {
        Object o = SimpleSpinnerAdapter.getSelectTag(spinner);
        if (o instanceof File) {
            return (File) o;
        }
        return null;
    }

    /**
     * 从存储卡组的文件夹中获取所有名字以.ydk结尾的文件，并将mPreLoadFile也加入到返回结果中
     *
     * @return 包含所有.ydk文件的文件列表，如果目录不存在或无法访问则返回null
     */
    protected List<File> getYdkFiles() {
        // 获取卡组文件夹路径并列出所有.ydk文件
        File dir = new File(mSettings.getResourcePath(), Constants.CORE_DECK_PATH);
        File[] files = dir.listFiles((file, s) -> s.toLowerCase(Locale.US).endsWith(Constants.YDK_FILE_EX));
        if (files != null) {
            List<File> list = new ArrayList<>(Arrays.asList(files));
            // 检查并添加预加载文件（如果存在且不在当前列表中）
            if (mPreLoadFile != null && mPreLoadFile.exists()) {
                boolean hasCur = false;
                for (File f : list) {
                    if (TextUtils.equals(f.getAbsolutePath(), mPreLoadFile.getAbsolutePath())) {
                        hasCur = true;
                        break;
                    }
                }
                if (!hasCur) {
                    list.add(mPreLoadFile);
                }
            }
            return list;
        }
        return null;
    }

    /**
     * 设置传参禁卡表的禁限，并更新相关适配器
     *
     * @param limitList 限制列表对象，如果为null则直接返回
     */
    protected void setLimitList(LimitList limitList) {
        if (limitList == null) return;
        // 检查新的限制列表是否与当前列表相同
        LimitList last = mDeckAdapater.getLimitList();//deckadapter只存在一种适用的表，可能是常规禁限表，可能是genesys表
        boolean nochanged = last != null && TextUtils.equals(last.getName(), limitList.getName());

        // 如果限制列表发生变化，则更新牌组适配器并通知数据变更
        if (!nochanged) {
            mDeckAdapater.setLimitList(limitList);
            requireActivity().runOnUiThread(() -> {
                mDeckAdapater.notifyItemRangeChanged(DeckItem.MainStart, DeckItem.MainEnd);
                mDeckAdapater.notifyItemRangeChanged(DeckItem.ExtraStart, DeckItem.ExtraEnd);
                mDeckAdapater.notifyItemRangeChanged(DeckItem.SideStart, DeckItem.SideEnd);
            });
        }
        // 更新卡片列表适配器的限制列表并通知数据变更
        mCardListAdapter.setLimitList(limitList);
        requireActivity().runOnUiThread(() -> mCardListAdapter.notifyDataSetChanged());

        // 根据是否有Genesys信用分上限值来显示计分板
        if (limitList.getCreditLimits() != null && limitList.getCreditLimits() > 0) {
            refreshDeckCreditCount();
            ll_genesys_scoreboard.setVisibility(View.VISIBLE);
        } else {
            ll_genesys_scoreboard.setVisibility(View.GONE);
        }

    }

    /**
     * 当前显示的卡组是否就是那份预加载卡组（卡组广场下载的 ydk、或从外部应用打开的 ydk）。
     * <p>
     * 必须按路径比较而不能比引用：{@code DeckLoader.readDeck} 每次都
     * {@code deckInfo.source = new File(ydkPath)} 重新建对象，适配器给出的 File 与
     * {@code mPreLoadFile} 永不会是同一个引用；用 {@code ==} 判定会让这类卡组点保存时
     * 落到普通分支把内容原样写回临时文件（cache 目录），deck 根目录下的未分类卡组里
     * 根本看不到这份卡组，却照样弹“保存成功”。
     *
     * @param ydk 适配器当前的卡组文件，可为 null
     * @return 确实是本次预加载的那份卡组时返回 true
     */
    protected boolean isPreLoadedDeck(File ydk) {
        return mPreLoadFile != null && ydk != null
                && TextUtils.equals(mPreLoadFile.getAbsolutePath(), ydk.getAbsolutePath());
    }

    /**
     * 对话框里预填的卡组名（不含 .ydk 扩展名，确定时自动补上）：目标目录（savePath 为空即 deck
     * 根目录，也就是未分类卡组）已经占了同名文件时，沿用 {@code GameUriManager#getDeckFile} 同款的
     * 避让规则给出“名称(2)”这类未占用的名字；重命名当场预填的就是自己那份文件，不算冲突，原样返回。
     * <p>
     * 不这样做的后果：卡组广场下载的卡组与本地已有卡组重名时（很常见，同一份卡组下两次），
     * 点确定只会得到一句“文件已存在”，仍然没有存进未分类。
     */
    protected String suggestDeckName(File oldYdk, String savePath, String deckName) {
        File dir = new File(TextUtils.isEmpty(savePath) ? mSettings.getDeckDir() : savePath);
        if (isNameFree(dir, oldYdk, deckName)) {
            return deckName;
        }
        for (int i = 2; i < 10; i++) {
            String candidate = deckName + "(" + i + ")";
            if (isNameFree(dir, oldYdk, candidate)) {
                return candidate;
            }
        }
        return deckName;
    }

    /** 目标目录里这个名字（自动补 .ydk）是否可用：不存在，或存在的就是待重命名的那份卡组本身 */
    private boolean isNameFree(File dir, File oldYdk, String deckName) {
        File target = new File(dir, deckName + YDK_FILE_EX);
        return !target.exists()
                || (oldYdk != null && TextUtils.equals(target.getAbsolutePath(), oldYdk.getAbsolutePath()));
    }

    protected void inputDeckName(File oldYdk, String savePath, boolean keepOld) {
        DialogPlus builder = new DialogPlus(getContext());
        builder.setTitle(R.string.intpu_name);
        EditText editText = new EditText(getContext());
        editText.setGravity(Gravity.TOP | Gravity.LEFT);
        editText.setInputType(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editText.setSingleLine();
        if (oldYdk != null) {
            // 预填的是卡组名而非完整文件名：去掉 .ydk 扩展名（确定时会自动补回），
            // 并先避开目标目录的同名卡组（重命名时仍为自己当前的名字）
            String oldName = oldYdk.getName();
            if (oldName.endsWith(YDK_FILE_EX)) {
                oldName = oldName.substring(0, oldName.length() - YDK_FILE_EX.length());
            }
            editText.setText(suggestDeckName(oldYdk, savePath, oldName));
        }
        builder.setContentView(editText);
        builder.setOnCloseLinster(DialogInterface::dismiss);
        builder.setLeftButtonListener((dlg, s) -> {
            CharSequence name = editText.getText();
            if (!TextUtils.isEmpty(name)) {
                String filename = String.valueOf(name);
                if (!filename.endsWith(YDK_FILE_EX)) {
                    filename += YDK_FILE_EX;
                }
                File ydk;
                if (TextUtils.isEmpty(savePath))
                    ydk = new File(mSettings.getDeckDir(), filename);
                else
                    ydk = new File(savePath, filename);
                if (ydk.exists()) {
                    YGOUtil.show(R.string.file_exist);
                    return;
                }
                if (!keepOld && oldYdk != null && oldYdk.exists()) {
                    if (oldYdk.renameTo(ydk)) {
                        dlg.dismiss();
                        // loadDeckFromFile 内部异步才更新“最后卡组路径”，这里先同步写入，
                        // 保证随后刷新对话框时能正确定位到重命名后卡组所在的分类并高亮该卡组
                        mSettings.setLastDeckPath(ydk.getAbsolutePath());
                        loadDeckFromFile(ydk);
                        // 重命名后同步刷新卡组管理对话框
                        syncDeckManageDialog();
                        // 改名只改文件名不改 ydk 里的 deckId：沿用该 deckId 把云端同一条记录的卡组名改掉，
                        // 不能留给下一次 synchronizeDecks 按名字认（名字变了会被当成新卡组另建一条）
                        DeckSquareApiUtil.syncDeckIdentityChangeAsync(ydk, oldYdk.getAbsolutePath());
                    }
                } else {
                    if (isPreLoadedDeck(oldYdk)) {
                        // 内容已落到 deck 目录下的正式卡组文件，预加载标记随之失效
                        mPreLoadFile = null;
                    }
                    dlg.dismiss();
                    // 目标分类目录可能被删过（或首次写入 deck 根目录），先保证它在，
                    // 否则 createNewFile 与随后的写文件都会静默失败
                    IOUtils.createFolder(ydk.getParentFile());
                    try {
                        boolean ret = ydk.createNewFile();
                    } catch (Throwable ignore) {
                    }
                    //新建卡组保留卡片不保留卡组id
                    save(ydk, true);
                    // loadDeckFromFile 内部异步才更新“最后卡组路径”，这里先同步写入，
                    // 保证随后刷新对话框时能正确定位到新卡组所在的分类并高亮该卡组
                    mSettings.setLastDeckPath(ydk.getAbsolutePath());
                    loadDeckFromFile(ydk);
                    // 新建卡组后同步刷新卡组管理对话框
                    syncDeckManageDialog();
                    //为新建卡组请求云端deckid并上传
                    if (SharedPreferenceUtil.getServerToken() != null) {
                        LoginToken loginToken = new LoginToken(SharedPreferenceUtil.getServerUserId(), SharedPreferenceUtil.getServerToken());
                        VUiKit.defer().when(() -> {
                            try {
                                List<MyDeckItem> deckItemList = new ArrayList<>();
                                MyDeckItem newItem = DeckUtil.getMyDeckItem(ydk);
                                deckItemList.add(newItem);
                                DeckSquareApiUtil.requestIdAndPushNewDecks(deckItemList, loginToken);
                            } catch (IOException e) {
                                return e;
                            }
                            return 0;
                        }).fail((e) -> {
                            LogUtil.e(TAG, "Upload new deck failed: " + e);
                        }).done((result) -> {
                            LogUtil.d(TAG, "New deck uploaded successfully");
                        });
                    }
                }
            } else {
                dlg.dismiss();
            }
        });
        builder.show();
    }

    protected void save(File ydk, boolean withoutId) {
        YGOUtil.show(mDeckAdapater.save(ydk, withoutId) ? R.string.save_tip_ok : R.string.save_tip_fail);
    }

    protected void save(File ydk) {
        save(ydk, false);
    }

    /**
     * 备份卡组：在候选目录里选第一个与源卡组目录互不相同的目录，先在同级临时目录生成完整副本，
     * 成功后再替换旧备份，并记录本次成功备份的位置与时间。
     */
    protected void doBackUpDeck() {
        File tmp = null;
        File oldDir = null;
        File target = null;
        boolean replaceStarted = false;
        try {
            File src = new File(mSettings.getDeckDir()).getCanonicalFile();
            for (File candidate : SharedStoragePaths.deckBackupWriteCandidates()) {
                File canonical = candidate.getCanonicalFile();
                if (!SharedStoragePaths.isPathOverlap(src, canonical)) {
                    target = canonical;
                    break;
                }
            }
            if (target == null) {
                YGOUtil.show(R.string.deck_backup_path_conflict);
                return;
            }
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                throw new IOException("Cannot create backup parent dir: " + parent);
            }
            tmp = createUniqueSibling(parent, ".deck_backup_tmp_");
            if (!tmp.mkdirs()) {
                throw new IOException("Cannot create temp backup dir: " + tmp);
            }
            FileUtils.copyDir(src.getPath(), tmp.getAbsolutePath(), true);
            File[] subYdks = tmp.listFiles();
            if (subYdks != null) {
                for (File files : subYdks) {
                    if (files.isFile() && files.getName().contains("-") && files.getName().contains(" new cards")) {
                        files.delete();
                    }
                }
            }
            // 旧备份先改名为旁路目录，新备份落位失败时统一在 catch 回滚；改名失败立即中止，绝不删旧备份
            if (target.exists()) {
                oldDir = createUniqueSibling(parent, ".deck_backup_old_");
                if (!target.renameTo(oldDir)) {
                    throw new IOException("Cannot move old backup aside: " + target);
                }
            }
            replaceStarted = true;
            if (!tmp.renameTo(target)) {
                FileUtils.copyDir(tmp.getAbsolutePath(), target.getAbsolutePath(), true);
                FileUtils.deleteDir(tmp);
            }
            tmp = null;
            if (!target.isDirectory()) {
                throw new IOException("Backup replace failed: " + target);
            }
            // 新备份已完整落位：立即结束回滚保护范围，后续清理/记录/提示异常绝不误删新备份
            replaceStarted = false;
        } catch (Throwable e) {
            LogUtil.e(Constants.TAG, "卡组备份失败", e);
            if (tmp != null && tmp.exists()) {
                FileUtils.deleteDir(tmp);
            }
            // 旧备份已被改名但新备份未完成时，清理残缺 target 并把旧备份恢复回原位
            if (oldDir != null && oldDir.exists()) {
                try {
                    if (target != null && target.exists()) {
                        FileUtils.deleteDir(target);
                    }
                    if (oldDir.isDirectory()) {
                        if (!oldDir.renameTo(target)) {
                            FileUtils.copyDir(oldDir.getAbsolutePath(), target.getAbsolutePath(), true);
                            FileUtils.deleteDir(oldDir);
                        }
                    } else if (!oldDir.renameTo(target)) {
                        throw new IOException("Cannot restore old backup: " + target);
                    }
                    Log.i(Constants.TAG, "卡组备份失败，旧备份已回滚到 " + target);
                } catch (Throwable rollbackError) {
                    LogUtil.e(Constants.TAG, "卡组备份回滚失败，旧备份保留在 " + oldDir.getAbsolutePath(), rollbackError);
                }
            } else if (replaceStarted && target != null && target.exists()) {
                //此前没有旧备份但首次落位中途失败：清掉不完整的残留目录，避免日后误当完整备份恢复
                FileUtils.deleteDir(target);
            }
            YGOUtil.show(e + "");
            return;
        }
        // 以下均为备份成功后的收尾：失败只记日志，不回滚、不改报备份失败
        try {
            mSettings.getSharedPreferences().putString(SharedStoragePaths.KEY_LAST_BACKUP_PATH, target.getAbsolutePath());
            mSettings.getSharedPreferences().putLong(SharedStoragePaths.KEY_LAST_BACKUP_TIME, System.currentTimeMillis());
        } catch (Throwable prefError) {
            Log.w(Constants.TAG, "保存卡组备份记录失败: " + prefError);
        }
        // 只有确认新备份完整落位后才清理旧备份
        if (oldDir != null) {
            FileUtils.deleteDir(oldDir);
        }
        Log.i(Constants.TAG, "卡组已备份到 " + target.getAbsolutePath());
        String msg = getString(R.string.deck_backup_done_path, target.getAbsolutePath());
        try {
            if (!target.getCanonicalPath().equals(new File(Constants.ORI_DECK).getCanonicalPath())) {
                msg += "\n" + getString(R.string.deck_backup_private_warn);
            }
        } catch (Throwable pathError) {
            Log.w(Constants.TAG, "检查备份目录路径失败: " + pathError);
        }
        YGOUtil.show(msg);
    }

    /**
     * 还原卡组：只选一份最近一次完成的完整备份（优先上次成功备份记录，否则取内容最新的备份目录），
     * 不再合并所有历史备份；默认保留当前已有同名卡组，覆盖需二次确认并明确提示覆盖风险。
     */
    protected void doRestoreDeck() {
        List<File> candidates = SharedStoragePaths.deckBackupCandidates();
        final File deckDir = new File(mSettings.getDeckDir());
        final String lastPath = mSettings.getSharedPreferences()
                .getString(SharedStoragePaths.KEY_LAST_BACKUP_PATH, "");
        File selected = null;
        long bestModified = -1;
        for (File candidate : candidates) {
            if (SharedStoragePaths.isPathOverlap(candidate, deckDir) || !candidate.isDirectory()) {
                continue;
            }
            if (!TextUtils.isEmpty(lastPath) && candidate.getAbsolutePath().equals(lastPath)) {
                selected = candidate;
                break;
            }
            long modified = newestModified(candidate);
            if (modified > bestModified) {
                bestModified = modified;
                selected = candidate;
            }
        }
        if (selected == null) {
            LogUtil.i(Constants.TAG, "未找到卡组备份（公共与私有位置都没内容）");
            YGOUtil.show(R.string.deck_restore_no_backup);
            return;
        }
        final File source = selected;
        DialogPlus builder = new DialogPlus(getContext());
        builder.setTitle(R.string.deck_restore);
        builder.setMessage(getString(R.string.deck_restore_source, source.getAbsolutePath()));
        builder.setLeftButtonText(R.string.deck_restore_keep);
        builder.setLeftButtonListener((dialog, which) -> {
            dialog.dismiss();
            doRestoreDeckFrom(source, false);
        });
        builder.setRightButtonText(R.string.deck_restore_overwrite);
        builder.setRightButtonListener((dialog, which) -> {
            dialog.dismiss();
            confirmOverwriteRestore(source);
        });
        builder.show();
    }

    private void confirmOverwriteRestore(File source) {
        DialogPlus dialog = new DialogPlus(getContext());
        dialog.setTitle(R.string.deck_restore);
        dialog.setMessage(R.string.deck_restore_overwrite_warn);
        dialog.setLeftButtonText(R.string.Cancel);
        dialog.setLeftButtonListener((dlg, which) -> dlg.dismiss());
        dialog.setRightButtonText(R.string.OK);
        dialog.setRightButtonListener((dlg, which) -> {
            dlg.dismiss();
            doRestoreDeckFrom(source, true);
        });
        dialog.show();
    }

    private void doRestoreDeckFrom(File source, boolean overwrite) {
        try {
            FileUtils.copyDir(source.getAbsolutePath(), mSettings.getDeckDir(), overwrite);
            Log.i(Constants.TAG, "卡组从 " + source.getAbsolutePath() + " 还原完成，overwrite=" + overwrite);
        } catch (Throwable e) {
            LogUtil.e(Constants.TAG, "卡组还原失败", e);
            YGOUtil.show(e + "");
            return;
        }
        YGOUtil.show(R.string.done);
    }

    private static File createUniqueSibling(File parent, String prefix) throws IOException {
        File f = File.createTempFile(prefix, ".tmp", parent);
        if (!f.delete()) {
            throw new IOException("Cannot reserve temp path: " + f);
        }
        return f;
    }

    private static long newestModified(File file) {
        long max = file.lastModified();
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                max = Math.max(max, newestModified(child));
            }
        }
        return max;
    }

}
