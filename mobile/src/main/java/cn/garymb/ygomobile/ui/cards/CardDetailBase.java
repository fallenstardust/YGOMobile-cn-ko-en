package cn.garymb.ygomobile.ui.cards;

import static cn.garymb.ygomobile.Constants.ASSET_ATTR_RACE;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Message;
import android.text.SpannableString;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.util.SparseArray;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AnimationUtils;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;

import com.bm.library.PhotoView;
import com.feihua.dialogutils.util.DialogUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Stack;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.core.IrrlichtBridge;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.loader.CardLoader;
import cn.garymb.ygomobile.loader.ImageLoader;
import cn.garymb.ygomobile.ui.activities.BaseActivity;
import cn.garymb.ygomobile.ui.adapters.BaseAdapterPlus;
import cn.garymb.ygomobile.ui.widget.Shimmer;
import cn.garymb.ygomobile.ui.widget.ShimmerTextView;
import cn.garymb.ygomobile.utils.BitmapUtil;
import cn.garymb.ygomobile.utils.CardUtils;
import cn.garymb.ygomobile.utils.DownloadUtil;
import cn.garymb.ygomobile.utils.FileUtils;
import cn.garymb.ygomobile.utils.YGOUtil;
import ocgcore.CardManager;
import ocgcore.DataManager;
import ocgcore.MultiLangData;
import ocgcore.PackManager;
import ocgcore.StringManager;
import ocgcore.data.Card;
import ocgcore.enums.CardAttribute;
import ocgcore.enums.CardRace;
import ocgcore.enums.CardType;


/**
 * Card detail view holder, base layer of the split inheritance chain
 * (CardDetailBase <- CardDetailMid <- CardDetail). Owns all shared view
 * and state fields, the download handler, the shimmer/animation and
 * favorite toggles, the small public accessor API, the quoted-keyword
 * span highlighters, the related/query card resolvers and the nested
 * listener contracts.
 */
abstract class CardDetailBase extends BaseAdapterPlus.BaseViewHolder {

    protected static final int TYPE_DOWNLOAD_CARD_IMAGE_OK = 0;
    protected static final int TYPE_DOWNLOAD_CARD_IMAGE_EXCEPTION = 1;
    protected static final int TYPE_DOWNLOAD_CARD_IMAGE_ING = 2;

    protected static final String TAG = String.valueOf(CardDetail.class);
    protected CardManager cardManager;
    protected PackManager packManager;
    protected CardLoader cardLoader;
    protected ImageView cardImage, icon, icon_star, icon_attribute, icon_race;
    protected TextView name, desc, type, level, attrView, race, cardAtk, cardDef, setName, otView, detailCardScale, cardCode;
    protected TextView tv_loading;
    protected LinearLayout btn_related, ll_pack, faq, addMain, addSide;
    protected ShimmerTextView packName;
    protected ImageButton close;
    protected View linkArrow, layoutDetailPScale, monsterLayout, lbSetCode, mImageFav, atkdefView;
    protected ImageLoader imageLoader;

    protected StringManager mStringManager;
    protected BaseActivity mContext;
    protected int curPosition;
    protected Card mCardInfo;
    protected CardListProvider mProvider;
    protected OnDeckManagerCardClickListener mListener;
    protected DialogUtils dialog;
    protected PhotoView photoView;
    protected LinearLayout ll_bar, ll_btn;
    protected ProgressBar pb_loading;
    protected Button btn_redownload, btn_share;
    protected boolean isDownloadCardImage = true;
    @SuppressLint("HandlerLeak")
    Handler handler = new Handler() {

        @Override
        public void handleMessage(@NonNull Message msg) {
            super.handleMessage(msg);
            switch (msg.what) {
                case TYPE_DOWNLOAD_CARD_IMAGE_OK:
                    isDownloadCardImage = true;
                    ll_bar.startAnimation(AnimationUtils.loadAnimation(context, R.anim.out_from_bottom));
                    ll_bar.setVisibility(View.GONE);
                    imageLoader.bindImage(photoView, msg.arg1, ImageLoader.Type.origin);
                    imageLoader.bindImage(cardImage, msg.arg1, ImageLoader.Type.middle);
                    if (mListener != null) {
                        mListener.onImageUpdate(mCardInfo);
                    }
                    break;
                case TYPE_DOWNLOAD_CARD_IMAGE_ING:
                    tv_loading.setText(msg.arg1 + "%");
                    pb_loading.setProgress(msg.arg1);
                    break;
                case TYPE_DOWNLOAD_CARD_IMAGE_EXCEPTION:
                    isDownloadCardImage = true;
                    ll_bar.startAnimation(AnimationUtils.loadAnimation(context, R.anim.out_from_bottom));
                    ll_bar.setVisibility(View.GONE);
                    YGOUtil.show("error" + msg.obj);
                    break;

            }
        }
    };
    protected List<String> spanStringList = new ArrayList<>();
    protected Shimmer shimmer;
    protected boolean mShowAdd = false;
    protected OnFavoriteChangedListener mOnFavoriteChangedListener;
    protected String mCurrentSearchKeyword = null;
    protected boolean mHideRelatedButton = false;

    /** 卡详多语言 tab（用户规格，与决斗内卡详同口径）：当前显示语言下标（对齐 languageEnum） */
    protected int displayLang = MultiLangData.resolveMainLangIndex();
    /** dialog_cardinfo 的 6 个语言 tab（CardDetail 构造注入；横竖屏同套布局仅此一份） */
    protected TextView[] langTabs;
    /** 语言 tab 整行容器（layout_card_lang_tabs，CardDetail 构造注入）：只有一种语言文本时整行 GONE */
    protected View langTabsContainer;
    /** 卡详引号高亮/关键词过滤后台执行（用户规格：切语言/开卡详不再阻塞主线程等全表过滤） */
    private static final java.util.concurrent.ExecutorService FILTER_EXECUTOR =
            java.util.concurrent.Executors.newFixedThreadPool(2);
    /** 绑定的代际：切换卡/切语言/再次绑定时自增，后台过滤任务完成时过期即丢弃 */
    private volatile int langBindSeq;
    public void toggleAnimation(ShimmerTextView target) {
        if (shimmer != null && shimmer.isAnimating()) {
            shimmer.cancel();
        } else {
            shimmer = new Shimmer();
            shimmer.start(target);
        }
    }
    /**
     * 收藏卡片
     */
    public void doMyFavorites(Card cardInfo) {
        boolean ret = CardFavorites.get().toggle(cardInfo.Code);
        mImageFav.setSelected(ret);
        if (mOnFavoriteChangedListener != null) {
            mOnFavoriteChangedListener.onFavoriteChange(cardInfo, ret);
        }
    }

    public ImageView getCardImage() {
        return cardImage;
    }

    public void hideClose() {
        close.setVisibility(View.GONE);
    }

    public void showAdd() {
        mShowAdd = true;
        addSide.setVisibility(View.VISIBLE);
        addMain.setVisibility(View.VISIBLE);
    }

    /**
     * 与 {@link #showAdd()} 对称：卡组不可编辑（人机卡组/卡包展示分类）时收起“加入主/副卡组”两键。
     * mShowAdd 同步置假，否则 setCardInfo 里“按 mShowAdd 重新显隐”的分支会在换卡展示时把两键拉回来。
     */
    public void hideAdd() {
        mShowAdd = false;
        addSide.setVisibility(View.INVISIBLE);
        addMain.setVisibility(View.INVISIBLE);
    }

    public void hideRelatedButton() {
        mHideRelatedButton = true;
        btn_related.setVisibility(View.INVISIBLE);
    }

    public View getView() {
        return view;
    }

    public BaseActivity getContext() {
        return mContext;
    }

    public void setOnCardClickListener(OnDeckManagerCardClickListener listener) {
        mListener = listener;
    }

    public void setCallBack(OnFavoriteChangedListener callBack) {
        mOnFavoriteChangedListener = callBack;
    }

    public void setCurrentSearchKeyword(String keyword) {
        mCurrentSearchKeyword = keyword;
    }

    public int getCurPosition() {
        return curPosition;
    }

    public CardListProvider getProvider() {
        return mProvider;
    }

    public Card getCardInfo() {
        return mCardInfo;
    }

    protected void showPackList(Card cardInfo) {
        Integer idToUse = cardInfo.getCode();
        mListener.onShowCardList(packManager.getCards(cardLoader, idToUse), false);
    }

    // ==================== 卡详多语言 tab（用户新规格，与 CardInfoBinder 同口径） ====================

    /** 当前语言是否为主数据语言（主语言保留关键词高亮/引号点击的原有管线） */
    protected boolean isMainLang() {
        return displayLang == MultiLangData.resolveMainLangIndex();
    }

    /** 当前语言下的字符串管理器（属性/种族/类型/字段名）：主语言用主 strings.conf，缺数据回退 */
    protected StringManager localizedStringManager() {
        if (!isMainLang()) {
            StringManager localized = MultiLangData.get().getStringManager(displayLang);
            if (localized != null) return localized;
        }
        return mStringManager != null ? mStringManager : DataManager.get().getStringManager();
    }

    /** 语言 tab 点击：切到该语言并按新语言重绑当前卡的显示文本 */
    protected void onLangTabClicked(int lang) {
        if (lang == displayLang) return;
        if (lang != MultiLangData.resolveMainLangIndex() && !MultiLangData.get().isReady(lang)) {
            // 后台尚未载入完该语言：提示并忽略本次点击（下次开启卡详时刷新后即可点）
            YGOUtil.show("该语言数据载入中，请稍候");
            return;
        }
        displayLang = lang;
        refreshLangTabs();
        bindLocalizedTexts(mCardInfo);
    }

    /** 换卡时回到“资料语言”默认显示（用户规格：语言 tab 切换只对当前这张卡生效，
     *  点开其他卡片时按设置里的资料语言显示、tab 选中也回到该语言） */
    protected void resetLangToMain() {
        displayLang = MultiLangData.resolveMainLangIndex();
        refreshLangTabs();
    }

    /** 刷新语言 tab：选中项白框金字，未就绪的非主语言半透明（提示暂不可用）；
     *  当前卡在非主语言 cdb 里没有对应文本时该语言 tab 直接隐藏（用户规格） */
    protected void refreshLangTabs() {
        if (langTabs == null) return;
        int main = MultiLangData.resolveMainLangIndex();
        int code = mCardInfo != null ? mCardInfo.Code : -1;
        // 用户规格（仅 dialog_cardinfo）：当前卡只有一种语言文本时整行 tab 用 INVISIBLE
        // 占位隐藏（不 GONE，行高不随语言数变化；点到多种语言卡再显示）
        if (langTabsContainer != null) {
            langTabsContainer.setVisibility(hasMultiLangText(code) ? View.VISIBLE : View.INVISIBLE);
        }
        for (int pos = 0; pos < langTabs.length; pos++) {
            TextView tab = langTabs[pos];
            if (tab == null) continue;
            // 位置→语言换算（用户规格：tab 显示顺序中/日/韩/英/西/葡）
            int lang = MultiLangData.TAB_ORDER[pos];
            boolean selected = lang == displayLang;
            boolean usable = lang == main || MultiLangData.get().isReady(lang);
            // 该语言已就绪却查不到当前卡的文本：隐藏 tab（INVISIBLE 占位不改变布局宽度）
            boolean show = !usable || hasLangText(lang, code);
            tab.setVisibility(show ? View.VISIBLE : View.INVISIBLE);
            tab.setBackgroundResource(selected ? R.drawable.selected
                    : R.drawable.button_radius_black_transparents);
            tab.setTextColor(selected ? YGOUtil.c(R.color.gold) : YGOUtil.c(R.color.white));
            tab.setAlpha(usable ? 1f : 0.35f);
        }
    }

    /** 指定卡在指定语言是否有对应文本（用户规格：无文本则该语言 tab 隐藏）。
     *  文本随主表初始化缓存在每张 Card 的 6 语言槽位上，直接读槽位 O(1)；
     *  主语言与无展示卡（code<=0）按有文本处理 */
    private boolean hasLangText(int lang, int code) {
        if (code <= 0) return true;
        int main = MultiLangData.resolveMainLangIndex();
        if (lang == main) return true;
        Card mainCard = cardManager != null ? cardManager.getCard(code) : null;
        return mainCard != null && mainCard.hasLangText(lang, main);
    }

    /** 当前卡是否具备多语言文本（除主语言外至少还有一个语言有文本）：用户规格——
     *  只有一种语言文本时整个语言 tab 行 GONE 隐藏，点开有多种语言的卡再重新显示；
     *  无展示卡（code<=0）视为无多语言 */
    private boolean hasMultiLangText(int code) {
        if (code <= 0) return false;
        Card mainCard = mCardInfo != null && mCardInfo.Code == code ? mCardInfo
                : (cardManager != null ? cardManager.getCard(code) : null);
        if (mainCard == null) return false;
        int main = MultiLangData.resolveMainLangIndex();
        for (int lang = 0; lang < MultiLangData.LANG_COUNT; lang++) {
            if (lang == main) continue;
            if (mainCard.hasLangText(lang, main)) return true;
        }
        return false;
    }

    /**
     * 按当前语言绑定卡名/卡片类型/属性/种族/字段/效果文本（setCardInfo 与 tab 切换共用）。
     * 用户规格（性能）：卡名/属性/字段与纯文本描述先同步上屏，耗时的引号高亮可查询判定
     * （全表过滤）与相关卡计算放子线程，完成后回主线程替换文本并刷新关联按钮；
     * 切语言/换卡时旧任务按 langBindSeq 代际丢弃。
     */
    protected void bindLocalizedTexts(Card cardInfo) {
        if (cardInfo == null || name == null) return;
        // 6 语言文本随主表初始化缓存在卡上槽位（缺该语言回退主语言），O(1) 取值
        String langName = cardInfo.getNameForLang(displayLang);
        String langDesc = cardInfo.getDescForLang(displayLang);
        boolean unknown = "Unknown".equals(cardInfo.Name);
        final String descText = unknown ? context.getString(R.string.tip_card_info_diff)
                : (langDesc != null ? langDesc : "");
        final String keyword = mCurrentSearchKeyword;
        final int seq = ++langBindSeq;
        // 卡名与纯文本描述先同步上屏（无过滤开销）
        if (keyword != null && !keyword.isEmpty()) {
            name.setText(highlightKeywordBackground(langName, keyword));
        } else {
            name.setText(langName);
        }
        if (desc != null) desc.setText(descText);
        StringManager stringManager = localizedStringManager();
        if (type != null) {
            type.setText(CardUtils.getAllTypeString(cardInfo, stringManager).replace("/", "|"));
        }
        if (attrView != null) attrView.setText(stringManager.getAttributeString(cardInfo.Attribute));
        if (race != null) race.setText(stringManager.getRaceString(cardInfo.Race));
        if (setName != null) {
            setName.setText("");
            int index = 0;
            for (long set : cardInfo.getSetCode()) {
                if (set > 0) {
                    if (index != 0) setName.append("\n");
                    setName.append(stringManager.getSetName(set));
                    index++;
                }
            }
            boolean hasSet = !TextUtils.isEmpty(setName.getText());
            setName.setVisibility(hasSet ? View.VISIBLE : View.INVISIBLE);
            if (lbSetCode != null) lbSetCode.setVisibility(hasSet ? View.VISIBLE : View.INVISIBLE);
        }
        // 每次绑定顺带刷新 tab 可用态（数据可能刚就绪；本弹窗未注册全局监听，避免静态单例持引用）
        refreshLangTabs();
        // 子线程过滤任务：引号解析 + 可查询判定（全表过滤）+ 相关卡计算，不触视图
        final Card card = cardInfo;
        FILTER_EXECUTOR.execute(() -> {
            if (seq != langBindSeq) return;
            List<String> keywords = new ArrayList<>();
            final SpannableString spannable = buildHighlightSpans(descText, keyword, keywords);
            if (seq != langBindSeq) return;
            final List<Card> related = relatedCards(card, keywords);
            handler.post(() -> {
                if (seq != langBindSeq || desc == null) return;
                spanStringList.clear();
                spanStringList.addAll(keywords);
                desc.setText(spannable);
                desc.setMovementMethod(LinkMovementMethod.getInstance());
                // 关联卡按钮显隐隨后台结果刷新（原在 setCardInfo 主线程同步算，现已下沉子线程）
                if (!mHideRelatedButton && btn_related != null) {
                    btn_related.setVisibility(related != null && !related.isEmpty()
                            ? View.VISIBLE : View.INVISIBLE);
                }
            });
        });
    }

    /**
     * 引号高亮构建（用户规格：切语言/开卡详的关键词过滤放子线程，本方法不触碰视图、
     * 不写共享字段，后台线程可调）：解析「」、ASCII "" 与弯引号“”引用文本，
     * queryable 判可查为蓝色可点、否则白色带下划线；searchKeyword 非空时再叠搜索词灰底。
     * 解析出的引用词写入 outKeywords。
     */
    protected SpannableString buildHighlightSpans(String text, String searchKeyword, List<String> outKeywords) {
        SpannableString spannableString = new SpannableString(text);
        outKeywords.clear();
        QuoteType currentQuoteType = QuoteType.NONE;
        Stack<Integer> stack = new Stack<>();
        int start = -1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (currentQuoteType) {
                case NONE:
                    if (c == '「') {
                        currentQuoteType = QuoteType.ANGLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '"') {
                        currentQuoteType = QuoteType.DOUBLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '\u201c') {
                        // “ （中文弯双引号）：中文卡表里的“英文双引号”引述，与 "" 同口径高亮
                        currentQuoteType = QuoteType.CURLY_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    }
                    break;
                case ANGLE_QUOTE:
                    if (c == '「') {
                        stack.push(i);
                    } else if (c == '」' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpanForCombined(spannableString, start, i,
                                    queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            outKeywords.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        }
                    }
                    break;
                case DOUBLE_QUOTE:
                    if (c == '"' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpanForCombined(spannableString, start, i,
                                    queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            outKeywords.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                        }
                    }
                    break;
                case CURLY_QUOTE:
                    if (c == '\u201d' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpanForCombined(spannableString, start, i,
                                    queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            outKeywords.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                        }
                    }
                    break;
            }
        }
        if (searchKeyword != null && !searchKeyword.isEmpty()) {
            SpannableString keywordHighlighted = highlightKeywordBackground(text, searchKeyword);
            BackgroundColorSpan[] spans = keywordHighlighted.getSpans(0, text.length(), BackgroundColorSpan.class);
            for (BackgroundColorSpan span : spans) {
                int spanStart = keywordHighlighted.getSpanStart(span);
                int spanEnd = keywordHighlighted.getSpanEnd(span);
                spannableString.setSpan(new BackgroundColorSpan(YGOUtil.c(R.color.item_bg)), spanStart, spanEnd, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return spannableString;
    }

    public void setHighlightTextWithClickableSpans(String text) {
        SpannableString spannableString = new SpannableString(text);
        spanStringList.clear(); // 清空之前的高亮文本列表
        // 解析器状态
        QuoteType currentQuoteType = QuoteType.NONE;
        Stack<Integer> stack = new Stack<>();
        int start = -1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            switch (currentQuoteType) {
                case NONE:
                    if (c == '「') {
                        currentQuoteType = QuoteType.ANGLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '"') {
                        currentQuoteType = QuoteType.DOUBLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '\u201c') {
                        // “ （中文弯双引号）：中文卡表里的“英文双引号”引述，与 "" 同口径高亮
                        currentQuoteType = QuoteType.CURLY_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    }
                    break;

                case ANGLE_QUOTE:
                    if (c == '「') {
                        stack.push(i);
                    } else if (c == '」' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            // 使用 queryable 方法判断是否高亮
                            applySpan(spannableString, start, i, queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            spanStringList.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        }
                    }
                    break;

                case DOUBLE_QUOTE:
                    if (c == '"' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpan(spannableString, start, i, queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            spanStringList.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                            // 对于嵌套的情况，只增加/减少栈中的元素而不应用样式
                        }
                    }
                    break;

                case CURLY_QUOTE:
                    if (c == '\u201d' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            applySpan(spannableString, start, i, queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            spanStringList.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                        }
                    }
                    break;
            }
        }
        desc.setText(spannableString);
        desc.setMovementMethod(LinkMovementMethod.getInstance());
    }

    protected void applySpan(SpannableString spannableString, int start, int end, int color) {
        // 设置颜色
        spannableString.setSpan(new ForegroundColorSpan(color), start, end, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
        // 设置点击监听
        spannableString.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                if (color != Color.WHITE) {
                    // 获取被点击的文本内容
                    String clickedText = ((TextView) widget).getText().subSequence(start, end).toString();
                    mListener.onSearchKeyWord(clickedText);
                } else {
                    YGOUtil.show(context.getString(R.string.searchresult) + context.getString(R.string.already_end));
                }

            }

            @Override
            public void updateDrawState(TextPaint ds) {
                // 可以在这里自定义点击状态下的样式，如去掉下划线
                ds.setUnderlineText(true);
            }
        }, start, end, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
    }
    protected SpannableString highlightKeywordBackground(String text, String keyword) {
        SpannableString spannableString = new SpannableString(text);
        if (text == null || keyword == null || keyword.isEmpty()) {
            return spannableString;
        }

        // 按空格分割关键词
        String[] keywords = keyword.trim().split("\\s+");
        
        // 对每个关键词进行高亮处理
        for (String singleKeyword : keywords) {
            if (singleKeyword.isEmpty()) {
                continue;
            }
            
            int startIndex = 0;
            while (startIndex < text.length()) {
                int index = text.indexOf(singleKeyword, startIndex);
                if (index == -1) {
                    break;
                }

                int endIndex = index + singleKeyword.length();
                BackgroundColorSpan bgSpan = new BackgroundColorSpan(YGOUtil.c(R.color.item_bg));
                spannableString.setSpan(bgSpan, index, endIndex, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);

                startIndex = endIndex;
            }
        }

        return spannableString;
    }

    /**
     * 同时应用搜索关键词背景高亮和引用文本可点击高亮
     * 先处理引用文本的可点击高亮，再叠加搜索关键词的背景高亮
     *
     * @param text          原始文本
     * @param searchKeyword 搜索关键词
     * @return 包含两种高亮效果的SpannableString
     */
    protected SpannableString applyBothHighlights(String text, String searchKeyword) {
        SpannableString spannableString = new SpannableString(text);
        spanStringList.clear();

        QuoteType currentQuoteType = QuoteType.NONE;
        Stack<Integer> stack = new Stack<>();
        int start = -1;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);

            switch (currentQuoteType) {
                case NONE:
                    if (c == '「') {
                        currentQuoteType = QuoteType.ANGLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '"') {
                        currentQuoteType = QuoteType.DOUBLE_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    } else if (c == '\u201c') {
                        // “ （中文弯双引号）：中文卡表里的“英文双引号”引述，与 "" 同口径高亮
                        currentQuoteType = QuoteType.CURLY_QUOTE;
                        start = i + 1;
                        stack.push(i);
                    }
                    break;

                case ANGLE_QUOTE:
                    if (c == '「') {
                        stack.push(i);
                    } else if (c == '」' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            if (!isAlreadyHighlighted(spannableString, start, i)) {
                                applySpanForCombined(spannableString, start, i, queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            }
                            spanStringList.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        }
                    }
                    break;

                case DOUBLE_QUOTE:
                    if (c == '"' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            if (!isAlreadyHighlighted(spannableString, start, i)) {
                                applySpanForCombined(spannableString, start, i, queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            }
                            spanStringList.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                        }
                    }
                    break;

                case CURLY_QUOTE:
                    if (c == '\u201d' && !stack.isEmpty()) {
                        stack.pop();
                        if (stack.isEmpty()) {
                            String quotedText = text.substring(start, i).trim();
                            if (!isAlreadyHighlighted(spannableString, start, i)) {
                                applySpanForCombined(spannableString, start, i, queryable(quotedText) ? YGOUtil.c(R.color.holo_blue_bright) : Color.WHITE);
                            }
                            spanStringList.add(quotedText);
                            currentQuoteType = QuoteType.NONE;
                        } else {
                            stack.push(i);
                        }
                    }
                    break;
            }
        }

        if (searchKeyword != null && !searchKeyword.isEmpty()) {
            SpannableString keywordHighlighted = highlightKeywordBackground(text, searchKeyword);
            BackgroundColorSpan[] spans = keywordHighlighted.getSpans(0, text.length(), BackgroundColorSpan.class);
            for (BackgroundColorSpan span : spans) {
                int spanStart = keywordHighlighted.getSpanStart(span);
                int spanEnd = keywordHighlighted.getSpanEnd(span);
                spannableString.setSpan(new BackgroundColorSpan(YGOUtil.c(R.color.item_bg)), spanStart, spanEnd, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        desc.setText(spannableString);
        desc.setMovementMethod(LinkMovementMethod.getInstance());

        return spannableString;
    }

    /**
     * 为合并高亮应用颜色和点击事件
     *
     * @param spannableString 要应用的SpannableString
     * @param start           起始位置
     * @param end             结束位置
     * @param color           文字颜色
     */
    protected void applySpanForCombined(SpannableString spannableString, int start, int end, int color) {
        spannableString.setSpan(new ForegroundColorSpan(color), start, end, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
        spannableString.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                if (color != Color.WHITE) {
                    String clickedText = ((TextView) widget).getText().subSequence(start, end).toString();
                    mListener.onSearchKeyWord(clickedText);
                } else {
                    YGOUtil.show(context.getString(R.string.searchresult) + context.getString(R.string.already_end));
                }
            }

            @Override
            public void updateDrawState(TextPaint ds) {
                ds.setUnderlineText(true);
            }
        }, start, end, SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    protected boolean isAlreadyHighlighted(SpannableString spannableString, int start, int end) {
        ForegroundColorSpan[] spans = spannableString.getSpans(start, end, ForegroundColorSpan.class);
        return spans.length > 0;
    }
    protected List<Card> queryList(String keyword) {
        // 获取关键词对应的 setcode
        long setcode = DataManager.get().getStringManager().getSetCode(keyword, true);
        // 从 cardManager 获取所有卡片
        SparseArray<Card> cards = cardManager.getAllCards();
        if (cards == null) {
            return new ArrayList<>();
        }
        // 用户规格：其他语言关键词也能命中（卡名/描述含任一非主语言文本的卡码集合，带缓存）
        Set<Integer> multiLangHits = MultiLangData.get().findOtherLangCodesByKeyword(
                keyword == null ? "" : keyword.toLowerCase(java.util.Locale.ROOT));
        // 使用 HashSet 来保存匹配的卡片，避免重复并提高查找效率
        Set<Card> matchingCards = new HashSet<>();
        // 建立CardInfo拥有的字段表
        List<Long> cardInfoSetCodes = new ArrayList<>();
        for (int i = 0; i < cards.size(); i++) {
            Card card = cards.valueAt(i);
            // 如果 card.Name 或 card.Desc 为 null，则跳过该卡片
            if (card.Name == null && card.Desc == null) continue;
            // 清空字段表以防重复累加
            cardInfoSetCodes.clear();
            // 将 card 的 setCode 转换为 List<Long>
            for (long setCode : card.getSetCode()) {
                if (setCode > 0) cardInfoSetCodes.add(setCode);
            }
            // 检查关键词是否有对应字段
            if (setcode > 0 && cardInfoSetCodes.contains(setcode)) {
                matchingCards.add(card);
            }
            // 检查关键词是否存在于卡片名字或描述中（含其他语言卡名/描述命中，用户规格）
            if ((card.Name != null && card.Name.contains(keyword)) ||
                    (card.Desc != null && card.Desc.contains(keyword)) ||
                    multiLangHits.contains(card.Code)) {
                matchingCards.add(card);
            }
        }
        // 将结果转换回 List<Card>
        return new ArrayList<>(matchingCards);
    }

    protected boolean queryable(String keyword) {
        List<Card> matchingCards = queryList(keyword);
        // 检查匹配结果
        if (matchingCards.isEmpty()) {
            return false; // 如果没有找到匹配的卡片，返回 false
        } else if (matchingCards.size() == 1) {
            // 如果只有一个匹配项，检查是否是当前卡片
            Card matchedCard = matchingCards.get(0);
            if (getCardInfo() != null && getCardInfo().equals(matchedCard)) {
                return false; // 如果是当前卡片，返回 false
            } else {
                return true; // 否则返回 true
            }
        } else {
            return true; // 如果有多个匹配项，返回 true
        }
    }

    protected boolean relatable(Card cardInfo) {
        List<Card> matchingCards = relatedCards(cardInfo);
        if (!matchingCards.isEmpty())
            return true;
        return false;
    }

    protected List<Card> relatedCards(Card cardInfo) {
        return relatedCards(cardInfo, new ArrayList<>(spanStringList));
    }

    /** 带显式关键词快照的版本（后台线程计算相关卡用，不读共享字段 spanStringList，只读线程安全） */
    protected List<Card> relatedCards(Card cardInfo, List<String> highlightedTexts) {
        if (cardInfo == null) {
            return new ArrayList<>();
        }
        SparseArray<Card> cards = cardManager.getAllCards();
        // 使用 HashSet 来保存匹配的卡片，避免重复并提高查找效率
        Set<Card> matchingCards = new HashSet<>();
        // highlightedTexts 由调用方给出快照，本方法只读不写
        // 将 cardInfo 的 setCode 转换为 Set<Long>
        Set<Long> cardInfoSetCodes = new HashSet<>();
        for (long setCode : cardInfo.getSetCode()) {
            if (setCode != 0) cardInfoSetCodes.add(setCode);
        }
        // 缺文本卡名为空时不按名字匹配，避免 contains("") 命中全部卡片
        boolean hasCardName = !TextUtils.isEmpty(cardInfo.Name);
        for (int i = 0; i < cards.size(); i++) {
            Card card = cards.valueAt(i);
            // 空值检查
            if (card.Name == null || card.Desc == null) continue;
            // 检查卡片名或描述是否包含给定卡片的名字
            if (hasCardName && !card.Name.equals(cardInfo.Name)) {
                if (card.Name.contains(cardInfo.Name) || card.Desc.contains(cardInfo.Name)) {
                    matchingCards.add(card);
                }
            }
            // 获取卡片的字段并检查是否有相同的字段
            for (long setCode : card.getSetCode()) {
                if (cardInfoSetCodes.contains(setCode)) {
                    if (!card.Name.equals(cardInfo.Name))
                        matchingCards.add(card);
                }
            }
            for (String keyword : highlightedTexts) {
                if (TextUtils.isEmpty(keyword)) continue;
                boolean nameMatch = card.Name != null && card.Name.equals(keyword);
                boolean descMatch = card.Desc != null && (card.Desc.contains("「" + keyword + "」") || card.Desc.contains("\"" + keyword + "\""));

                if (nameMatch || descMatch) { // 和关键词完全一致的视为关联卡
                    if (!card.Name.equals(cardInfo.Name))
                        matchingCards.add(card);
                }
            }
        }
        // 将结果转换回 List<Card>
        return new ArrayList<>(matchingCards);
    }
    // 定义引号类型
    protected enum QuoteType {NONE, DOUBLE_QUOTE, ANGLE_QUOTE, CURLY_QUOTE}

    public interface OnFavoriteChangedListener {
        void onFavoriteChange(Card card, boolean favorite);
    }

    public interface OnDeckManagerCardClickListener {
        void onOpenUrl(Card cardInfo);

        void onAddMainCard(Card cardInfo);

        void onAddSideCard(Card cardInfo);

        void onImageUpdate(Card cardInfo);

        void onSearchKeyWord(String keyword);

        void onShowCardList(List<Card> cardList, boolean sort);

        void onClose();
    }

    public static class OnCardSearcherCardClickListener implements OnDeckManagerCardClickListener {
        public OnCardSearcherCardClickListener() {
        }

        @Override
        public void onOpenUrl(Card cardInfo) {

        }

        @Override
        public void onClose() {
        }

        @Override
        public void onImageUpdate(Card cardInfo) {

        }

        @Override
        public void onSearchKeyWord(String keyword) {

        }

        @Override
        public void onShowCardList(List<Card> cardList, boolean sort) {

        }

        @Override
        public void onAddSideCard(Card cardInfo) {

        }

        @Override
        public void onAddMainCard(Card cardInfo) {

        }
    }

    protected CardDetailBase(View itemView) {
        super(itemView);
    }
}
