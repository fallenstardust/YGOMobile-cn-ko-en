package cn.garymb.ygomobile.loader;

import android.text.TextUtils;
import android.util.SparseArray;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Arrays;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.utils.CardSort;
import cn.garymb.ygomobile.utils.LogUtil;
import ocgcore.CardManager;
import ocgcore.DataManager;
import ocgcore.LimitManager;
import ocgcore.data.Card;
import ocgcore.data.LimitList;
import ocgcore.enums.LimitType;

/**
 * 包括LimitManager、CardManager、LimitList
 * <p>
 * LimitList负责判断禁止卡等
 * LimitManager、CardManager已封装成单例，使用时不需要构造实例
 */
public class CardLoader implements ICardSearcher {
    private final LimitManager mLimitManager;
    private final CardManager mCardManager;
    private CallBack mCallBack;
    private LimitList mLimitList;
    private LimitList mGenesys_LimitList;
    private static final String TAG = CardLoader.class.getSimpleName();
    private final static boolean DEBUG = false;

    public interface CallBack {
        void onSearchStart();

        void onLimitListChanged(LimitList limitList);

        void onSearchResult(List<Card> Cards, boolean isHide);

        void onResetSearch();
    }

    public CardLoader() {
        mLimitManager = DataManager.get().getLimitManager();
        mCardManager = DataManager.get().getCardManager();

        // 按“禁限是否生效 + 最后使用的表名”解析出应适用的表（见 LimitManager#effectiveLimit）：
        // 选了N/A（或设置里关掉禁限）时拿到的是无禁限空表，不会再退回“最新禁卡表”
        mLimitList = mLimitManager.effectiveLimit(false);
        mGenesys_LimitList = mLimitManager.effectiveLimit(true);
    }

    @Override
    public void setLimitList(LimitList limitList) {
        if (limitList == null) {
            return;
        }
        String name = limitList.getName();
        if (LimitManager.isNaLimitName(name)) {
            // N/A 表没有积分上限，不能靠它猜模式（会把“genesys 模式选 N/A”误判成常规表并把模式切走）：
            // 只把当前模式的表名记成 N/A，模式保持不变，各页面重进时按同一个口径解析回无禁限
            if (AppsSettings.get().getGenesysMode() == 1) {
                mGenesys_LimitList = limitList;
                AppsSettings.get().setLastGenesysLimit(name);
            } else {
                mLimitList = limitList;
                AppsSettings.get().setLastLimit(name);
            }
            return;
        }
        if (limitList.getCreditLimits() != null) {
            mGenesys_LimitList = limitList;
            AppsSettings.get().setLastGenesysLimit(name);
            AppsSettings.get().setGenesysMode(1);
        } else {
            mLimitList = limitList;
            AppsSettings.get().setLastLimit(name);
            AppsSettings.get().setGenesysMode(0);
        }
    }

    /**
     * @param ids
     * @param isSorted
     * @return
     */
    @Override
    public SparseArray<Card> readCards(List<Integer> ids, boolean isSorted) {
        if (!isOpen()) {
            return null;
        }
        SparseArray<Card> map = new SparseArray<>();
        if (isSorted) {
            for (Integer id : ids) {
                if (id != 0) {
                    map.put(id, mCardManager.getCard(id));
                }
            }
        } else {
            for (int i = 0; i < ids.size(); i++)
                map.put(i, mCardManager.getCard(ids.get(i)));
        }
        return map;
    }

    @Override
    public boolean isOpen() {
        return mCardManager.getCount() > 0;
    }

    public void setCallBack(CallBack callBack) {
        mCallBack = callBack;
    }

    public void loadData() {
        loadData(null, null);
    }

    /**
     * 获取限制列表
     * 这即是ICardSearcher的getLimitList()映射的方法
     *
     * @return 返回当前对象的限制列表，非空
     */
    @Override
    public @NonNull
    LimitList getLimitList() {
        //每次按AppsSettings中最新保存的表名与禁限开关重新解析，保证Spinner切换后立即生效；
        //选了N/A时解析结果就是无禁限空表，切卡组/重进页面都不会再套回某张真实的表
        LimitList effective = mLimitManager.effectiveLimit(false);
        if (effective != null) {
            mLimitList = effective;
        }
        return mLimitList;
    }

    @Override
    public @NonNull
    LimitList getGenesysLimitList() {
        LimitList effective = mLimitManager.effectiveLimit(true);
        if (effective != null) {
            mGenesys_LimitList = effective;
        }
        return mGenesys_LimitList;
    }

    public SparseArray<Card> readAllCardCodes() {
        return mCardManager.getAllCards();
    }

    private void loadData(List<CardSearchInfo> searchInfos, List<Integer> inCards) {
        if (!isOpen()) {
            return;
        }
        if (Constants.DEBUG)
            LogUtil.i(TAG, "searchInfo=" + searchInfos);
        if (mCallBack != null) {
            mCallBack.onSearchStart();
        }
        //Dialog wait = DialogPlus.show(context, null, context.getString(R.string.searching));
        VUiKit.defer().when(() -> {
            SparseArray<Card> cards = mCardManager.getAllCards();
            List<Card> list = new ArrayList<>();
            List<Card> keywordTmp = new ArrayList<>();
            for (int i = 0; i < cards.size(); i++) {
                Card card = cards.valueAt(i);
                if (inCards != null && !inCards.contains(card.getCode())) {
                    continue;
                }
                if (searchInfos == null || searchInfos.stream().anyMatch(searchInfo -> searchInfo.isValid(card))) {
                    if (searchInfos != null && card.Name.equals(searchInfos.get(0).getKeyWord().getValue())) {
                        // 完全命中卡名的卡走“置顶组”，不进普通结果组
                        // （不能再调 cards.remove(i)：getAllCards() 返回的就是 CardManager 的
                        // cardDataHashMap 本体，那样会把这张卡从全卡表里永久删掉，
                        // 而且索引前移会让下一张卡在当次搜索里被直接跳过）
                        keywordTmp.add(card);
                        continue;//避免重复
                    }
                    list.add(card);
                }
            }

            // 对列表进行排序
            list.sort(CardSort.ASC_inCards(inCards));
            // 完全命中卡名的置顶段 + 普通段：与 CardSearcherManagerBase.pinKeywordMatches
            // 同一口径，后者在展现层再保证一次（排序档位切换后仍然置顶）
            keywordTmp.addAll(list);
            return keywordTmp;
        }).fail((e) -> {
            if (mCallBack != null) {
                ArrayList<Card> noting = new ArrayList<Card>();
                mCallBack.onSearchResult(noting, false);
            }
            LogUtil.e("cc", "search", e);
            //wait.dismiss();
        }).done((tmp) -> {
            if (mCallBack != null) {
                mCallBack.onSearchResult(tmp, false);
            }
            //wait.dismiss();
        });
    }

    @Override
    public List<Card> sort(List<Card> cards) {
        cards.sort(CardSort.ASC);
        return cards;
    }

    private static final Comparator<Card> ASCode = (o1, o2) -> o1.Code - o2.Code;

    private static final Comparator<Card> ASC = (o1, o2) -> {
        if (o1.getStar() == o2.getStar()) {
            if (o1.Attack == o2.Attack) {
                return o2.Code - o1.Code;
            } else {
                return o2.Attack - o1.Attack;
            }
        } else {
            return o2.getStar() - o1.getStar();
        }
    };

    @Override
    public void onReset() {
        if (mCallBack != null) {
            mCallBack.onResetSearch();
        }
    }

    @Override
    public void search(List<CardSearchInfo> searchInfos) {
        String limitName = searchInfos.get(0).getLimitName();
        int limit = searchInfos.get(0).getLimitType();
        LimitList limitList = null;
        List<Integer> inCards = null;
        if (!TextUtils.isEmpty(limitName)) {
            if (limitName.toLowerCase().contains("genesys")) {
                limitList = mLimitManager.getGenesysLimit(limitName);
            } else {
                limitList = mLimitManager.getLimit(limitName);
            }

            setLimitList(limitList);
            if (limitList != null) {
                LimitType cardLimitType = LimitType.valueOf(limit);
                List<Integer> ids;
                if (cardLimitType == LimitType.Forbidden) {
                    ids = limitList.forbidden;
                } else if (cardLimitType == LimitType.Limit) {
                    ids = limitList.limit;
                } else if (cardLimitType == LimitType.SemiLimit) {
                    ids = limitList.semiLimit;
                } else if (cardLimitType == LimitType.GeneSys) {
                    ids = limitList.getGeneSysCodeList();
                } else if (cardLimitType == LimitType.All) {
                    ids = limitList.getCodeList();
                } else {
                    ids = null;
                }
                inCards = ids;
            }
        } else {
            setLimitList(null);
        }
        loadData(searchInfos, inCards);
    }

    @Override
    public void search(CardSearchInfo searchInfo) {
        search(new ArrayList<>(Arrays.asList(searchInfo)));
    }
}
