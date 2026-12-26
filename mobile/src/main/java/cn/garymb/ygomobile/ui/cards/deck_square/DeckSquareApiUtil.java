package cn.garymb.ygomobile.ui.cards.deck_square;

import android.os.Looper;

import com.google.gson.Gson;

import org.greenrobot.eventbus.EventBus;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import cn.garymb.ygomobile.AppsSettings;
import cn.garymb.ygomobile.Constants;
import cn.garymb.ygomobile.bean.events.DeckDeleteEvent;
import cn.garymb.ygomobile.bean.events.DeckFile;
import cn.garymb.ygomobile.bean.events.DeckUploadedEvent;
import cn.garymb.ygomobile.lite.R;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.BasicResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.DeckMultiIdResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.DownloadDeckResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.GetSquareDeckCondition;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginRequest;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.LoginToken;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.MyDeckResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.MyOnlineDeckDetail;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.PushDeckPublicState;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.PushMultiDeck;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.PushMultiResponse;
import cn.garymb.ygomobile.ui.cards.deck_square.api_response.SquareDeckResponse;
import cn.garymb.ygomobile.ui.cards.deck.MyDeckItem;
import cn.garymb.ygomobile.ui.plus.VUiKit;
import cn.garymb.ygomobile.utils.DeckUtil;
import cn.garymb.ygomobile.utils.IOUtils;
import cn.garymb.ygomobile.utils.LogUtil;
import cn.garymb.ygomobile.utils.OkhttpUtil;
import cn.garymb.ygomobile.utils.SharedPreferenceUtil;
import cn.garymb.ygomobile.utils.YGOUtil;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class DeckSquareApiUtil {

    private static final String TAG = "DeckSquareApiUtil";

    /** 在线备份卡组共享缓存（原由主界面卡组管理页持有，ygui 迁移后保留在工具类内） */
    private static final List<MyOnlineDeckDetail> ORIGINAL_DATA = new ArrayList<>();

    public static List<MyOnlineDeckDetail> getOriginalData() {
        return ORIGINAL_DATA;
    }

    public static boolean needLogin() {
        String serverToken = SharedPreferenceUtil.getServerToken();
        Integer serverUserId = SharedPreferenceUtil.getServerUserId();

        if (serverToken == null || serverUserId == -1) {
            return true;
        }
        return false;
    }

    /**
     * 如果未登录（不存在token），显示toast提示用户。如果已登录，返回token
     */
    public static LoginToken getLoginData() {
        String serverToken = SharedPreferenceUtil.getServerToken();
        Integer serverUserId = SharedPreferenceUtil.getServerUserId();

        if (serverToken == null || serverUserId == -1) {
            // 本方法会在后台线程执行（卡组同步），提示一律走 YGOUtil.show
            // 主线程投递，避免非 Looper 线程直接 Toast 抛异常
            YGOUtil.show(R.string.login_mycard);
            return null;
        }
        return new LoginToken(serverUserId, serverToken);

    }


    /**
     * 根据条件，分页查询卡组的列表（不查询卡组的内容，只查询卡组名、卡组id等概括性信息）
     *
     * @param condition
     * @return
     * @throws IOException
     */
    public static SquareDeckResponse getSquareDecks(GetSquareDeckCondition condition) throws IOException {

        SquareDeckResponse result = null;
        String url = "http://rarnu.xyz:38383/api/mdpro3/deck/list";
        Map<String, String> headers = new HashMap<>();

        headers.put("ReqSource", "YGOMobile");

        Map<String, Object> paramMap = new HashMap<>();

        paramMap.put("page", condition.getPage());
        paramMap.put("size", condition.getSize());
        paramMap.put("keyWord", condition.getKeyWord());
        paramMap.put("sortLike", condition.getSortLike());
        paramMap.put("sortRank", condition.getSortRank());
        paramMap.put("contributor", condition.getContributor());
        Response response = OkhttpUtil.synchronousGet(url, paramMap, headers);
        String responseBodyString = response.body().string();

        Gson gson = new Gson();
        result = gson.fromJson(responseBodyString, SquareDeckResponse.class);
        return result;
    }

    /**
     * 阻塞方法
     * 获取指定用户的卡组列表（只能用于获取登录用户本人的卡组）
     *
     * @param loginToken
     * @return
     */
    public static MyDeckResponse getUserDecks(LoginToken loginToken) throws IOException {

        if (loginToken == null) {
            YGOUtil.show("Login first");

            return null;
        }
        MyDeckResponse result = null;
        String url = "http://rarnu.xyz:38383/api/mdpro3/sync/" + loginToken.getUserId() + "/nodel";

        Map<String, String> headers = new HashMap<>();

        headers.put("ReqSource", "YGOMobile");
        headers.put("token", loginToken.getServerToken());

        Response response = OkhttpUtil.synchronousGet(url, null, headers);
        String responseBodyString = response.body().string();
        Gson gson = new Gson();
        result = gson.fromJson(responseBodyString, MyDeckResponse.class);
        result.chkId();


        if (result.code == 20) {//用户身份验证失败
            YGOUtil.show("Login first");
        }
        return result;
    }

    /**
     * 阻塞方法
     * 根据卡组ID查询一个卡组的内容，不需要传入token，可以查询已登录用户或其它未登录用户的卡组
     *
     * @param deckId
     * @return
     */
    public static DownloadDeckResponse getDeckById(String deckId) throws IOException {
        DownloadDeckResponse result = null;
        String url = "http://rarnu.xyz:38383/api/mdpro3/deck/" + deckId;

        Map<String, String> headers = new HashMap<>();
        headers.put("ReqSource", "YGOMobile");

        Response response = OkhttpUtil.synchronousGet(url, null, headers);
        String responseBodyString = response.body().string();


        Gson gson = new Gson();
        // Convert JSON to Java object using Gson
        result = gson.fromJson(responseBodyString, DownloadDeckResponse.class);
        LogUtil.i(TAG, "getDeckById: " + responseBodyString);


        return result;

    }

    /**
     * 阻塞方法，将对应于deckDataList、deckIdList的卡组内容json推送到服务器。
     * 如果在服务器存在deckId相同的记录，则更新卡组，deckName会覆盖服务器上的卡组名
     * 如果在服务器存在deckName相同、deckId不同的记录，则更新失败
     *
     * @param deckDataList
     * @param loginToken
     * @param deckIdList
     * @return
     * @throws IOException
     */
    private static PushMultiResponse pushDecks(List<MyDeckItem> deckDataList, LoginToken loginToken, List<String> deckIdList) throws IOException {
        List<PushMultiDeck.DeckData> decks = new ArrayList<>();
        if (deckDataList.size() != deckIdList.size()) {
            return null;
        }
        for (int i = 0; i < deckDataList.size(); i++) {
            MyDeckItem myDeckItem = deckDataList.get(i);
            String deckContent = DeckUtil.setDeckId(myDeckItem.getDeckPath(), loginToken.getUserId(), deckIdList.get(i));
            DeckUtil.saveFileToPath(myDeckItem.getDeckPath(), deckContent, myDeckItem.getUpdateTimestamp());//用于将新申请的deckid写入对应的本地卡组中，以免下次重复申请
            PushMultiDeck.DeckData data = new PushMultiDeck.DeckData();
            data.setDeckYdk(deckContent);
            data.setDeckType(myDeckItem.getDeckType());
            data.setDeckName(myDeckItem.getDeckName());
            data.setDeckCoverCard1(myDeckItem.getDeckCoverCard1());
            data.setDeckId(deckIdList.get(i));
            data.setDeckUpdateTime(myDeckItem.getUpdateTimestamp());
            decks.add(data);
        }
        return pushMultiDecks(decks, loginToken);

    }

    /**
     * 阻塞方法，推送新卡组的内容时使用。首先从服务器请求一个新的卡组id，之后将卡组上传到服务器
     * 首先调用服务端api获取卡组id，之后将卡组id设置到ydk中，之后调用服务器api将卡组上传
     * 首先获取卡组id，之后上传新卡组
     *
     * @param deckDataList
     * @param loginToken
     * @return
     * @throws IOException
     */
    public static PushMultiResponse requestIdAndPushNewDecks(List<MyDeckItem> deckDataList, LoginToken loginToken) throws IOException {
        if (loginToken == null) {
            return null;
        }
        if (deckDataList == null || deckDataList.isEmpty()) {
            return null;
        }
        Gson gson = new Gson();
        String getDeckIdUrl = "http://rarnu.xyz:38383/api/mdpro3/deck/deckIds";


        Map<String, String> headers = new HashMap<>();
        headers.put("ReqSource", "YGOMobile");
        headers.put("token", loginToken.getServerToken());

        Map<String, Object> paramMap = new HashMap<>();
        paramMap.put("count", deckDataList.size());
        Response response = OkhttpUtil.synchronousGet(getDeckIdUrl, paramMap, headers);
        DeckMultiIdResponse deckIdResult = gson.fromJson(response.body().string(), DeckMultiIdResponse.class);


        if (deckIdResult == null) {
            return null;
        }
        List<String> deckIdList = deckIdResult.getDeckId();//从服务器获取
        if (deckIdList == null) {
            return null;
        } else {
            LogUtil.i(TAG, "requestIdAndPushNewDecks deckIdList" + deckIdList);
        }

        PushMultiResponse result = pushDecks(deckDataList, loginToken, deckIdList);
        if (result != null) {
            // 新卡组已在云端落库：作废在线备份缓存并通知「我的在线卡组」页重新拉取，
            // 让刚上传的卡组立即出现在卡组管理对话框的在线备份列表里
            refreshOnlineDeckList();
        }
        return result;
    }

    /**
     * 新卡组上传成功后的收尾：在主线程清空在线备份共享缓存，并通知在线备份页重新拉取列表。
     * 清空而不是逐条插入：列表以服务器返回为准，避免本地拼装的条目与服务端字段（公开状态等）不一致。
     */
    private static void refreshOnlineDeckList() {
        Runnable task = () -> {
            ORIGINAL_DATA.clear();
            EventBus.getDefault().post(new DeckUploadedEvent());
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            VUiKit.post(task);
        }
    }

    /**
     * 批量上传已经在云上存在的卡组
     *
     * @param deckItems
     * @param loginToken
     * @return
     * @throws IOException
     */
    public static PushMultiResponse UploadMyDecks(List<MyDeckItem> deckItems, LoginToken loginToken) throws IOException {
        if (deckItems == null || deckItems.isEmpty()) {
            return null;
        }
        /* 构造 json */
        List<PushMultiDeck.DeckData> dataList = new ArrayList<>();
        for (MyDeckItem item : deckItems) {
            PushMultiDeck.DeckData data = new PushMultiDeck.DeckData();
            data.setDeckId(item.getDeckId());
            data.setDeckName(item.getDeckName());
            data.setDeckType(item.getDeckType());
            data.setDeckCoverCard1(item.getDeckCoverCard1());
            data.setDeckUpdateTime(item.getUpdateTimestamp());

            String deckContent = "";
            // 使用 Boolean.TRUE.equals() 避免空指针
            boolean isDelete = Boolean.TRUE.equals(item.isDelete());
            if (item.getDeckPath() == null || isDelete) {
                // 路径为空或删除操作：不读取文件内容
                data.setDelete(isDelete);

            } else {
                if (new File(item.getDeckPath()).exists()) {
                    // 文件存在时才读取并更新 deckId
                    deckContent = DeckUtil.setDeckId(item.getDeckPath(), loginToken.getUserId(), item.getDeckId());
                    DeckUtil.saveFileToPath(item.getDeckPath(), deckContent, item.getUpdateTimestamp());// 用于将新申请的 deckid 写入对应的本地卡组中，方便同步时进行比较
                } else {
                    // 文件不存在，标记为删除
                    LogUtil.e(TAG + ":UploadMyDecks", "卡组文件不存在，视为删除操作：" + item.getDeckPath());
                    data.setDelete(true);
                }
            }
            data.setDeckYdk(deckContent);
            LogUtil.w(TAG + ":UploadMyDecks", "*要上传的* 本地卡组:" + data.getDeckType() + "," + data.getDeckName() + "++id: " + data.getDeckId() + " 是否删除？: " + data.isDelete());
            dataList.add(data);
        }
        return pushMultiDecks(dataList, loginToken);
    }

    public static PushMultiResponse pushMultiDecks(List<PushMultiDeck.DeckData> dataList, LoginToken loginToken) throws IOException {
        if (dataList.isEmpty()) {
            return null;
        }
        String url = "http://rarnu.xyz:38383/api/mdpro3/sync/multi";
        Map<String, String> headers = new HashMap<>();
        headers.put("ReqSource", "YGOMobile");
        headers.put("token", loginToken.getServerToken());

        PushMultiResponse result = null;

        Gson gson = new Gson();
        PushMultiDeck pushMultiDeck = new PushMultiDeck();
        pushMultiDeck.setDeckContributor(SharedPreferenceUtil.getMyCardUserName());
        pushMultiDeck.setUserId(loginToken.getUserId());
        pushMultiDeck.setDecks(dataList);

        String json = gson.toJson(pushMultiDeck);
        Response response = OkhttpUtil.postJson(url, json, headers);
        String responseBodyString = response.body().string();

        result = gson.fromJson(responseBodyString, PushMultiResponse.class);
        LogUtil.i(TAG, "pushMultiDecks 上传多个卡组结果: " + responseBodyString);

        return result;
    }

    /**
     * 阻塞方法，给卡组点赞
     *
     * @param deckId
     */
    public static BasicResponse likeDeck(String deckId) throws IOException {

        BasicResponse result = null;

        String url = "http://rarnu.xyz:38383/api/mdpro3/deck/like/" + deckId;
        Map<String, String> headers = new HashMap<>();
        headers.put("ReqSource", "YGOMobile");
        Response response = OkhttpUtil.postJson(url, null, headers);
        String responseBodyString = response.body().string();

        Gson gson = new Gson();
        result = gson.fromJson(responseBodyString, BasicResponse.class);
        LogUtil.i(TAG, responseBodyString);

        return result;


    }

    /**
     * 阻塞方法，给卡组点赞
     *
     * @param deckId
     */
    public static BasicResponse setDeckPublic(String deckId, LoginToken loginToken, boolean publicState) throws IOException {
        BasicResponse result = null;

        String url = "http://rarnu.xyz:38383/api/mdpro3/deck/public";
        Map<String, String> headers = new HashMap<>();
        headers.put("ReqSource", "YGOMobile");
        headers.put("token", loginToken.getServerToken());

        Gson gson = new Gson();
        PushDeckPublicState pushData = new PushDeckPublicState();
        pushData.setPublic(publicState);
        pushData.setDeckId(deckId);
        pushData.setUserId(loginToken.getUserId());

        String json = gson.toJson(pushData);


        Response response = OkhttpUtil.postJson(url, json, headers);
        String responseBodyString = response.body().string();

        result = gson.fromJson(responseBodyString, BasicResponse.class);
        LogUtil.i(TAG, responseBodyString);

        return result;


    }

    public static LoginResponse login(String username, String password) throws IOException {
        LoginResponse result = null;

        String url = "https://sapi.moecube.com:444/accounts/signin";
        // Create request body using Gson
        Gson gson = new Gson();
        LoginRequest loginRequest = new LoginRequest(username, password);

        String json = gson.toJson(loginRequest);//"{\"id\":1,\"name\":\"John\"}";

        RequestBody body = RequestBody.create(
                MediaType.parse("application/json"), json);

        Request request = new Request.Builder()
                .url(url)
                .post(body)
                .build();

        OkHttpClient okHttpClient = new OkHttpClient();
        Response response = okHttpClient.newCall(request).execute();

        // Read the response body
        String responseBody = response.body().string();
        LogUtil.i(TAG, "Login Response body: " + responseBody);

        // Process the response
        if (response.isSuccessful()) {
            // Successful response (code 200-299)
            // Parse the JSON response if needed
            result = gson.fromJson(responseBody, LoginResponse.class);
            LogUtil.i(TAG, "Login response: " + result);
        } else {
            // Error response
            LogUtil.e(TAG, "Request failed: " + responseBody);
        }


        return result;

    }

    /**
     * 管理员使用，删除某卡组（听说可以删除别人的卡组，没试过）
     * 该api没有权限校验，慎用
     */
    public static void adminDelete(String deckId) {
        String url = "http://rarnu.xyz:38383/api/mdpro3/deck/" + deckId;
    }

    /** 云端记录用的卡组名一律不含 .ydk：历史上传把文件名原样传上去过，比对时两边都剥一次 */
    private static String onlineDeckNameOf(String deckName) {
        return deckName == null ? "" : IOUtils.tirmName(deckName, Constants.YDK_FILE_EX);
    }

    private static String emptyIfNull(String value) {
        return value == null ? "" : value;
    }

    /** 只按 ydk 内的 deckId 命中云端记录：改名、换分类都不会改变它 */
    private static MyOnlineDeckDetail findOnlineDeckById(List<MyOnlineDeckDetail> onlineDecks, String deckId) {
        if (onlineDecks == null || deckId == null || deckId.isEmpty()) {
            return null;
        }
        for (MyOnlineDeckDetail deck : onlineDecks) {
            if (deckId.equals(deck.getDeckId())) {
                return deck;
            }
        }
        return null;
    }

    /** 按“卡组名 + 分类名”命中云端记录：只给 ydk 里根本没有 deckId 的老卡组兜底 */
    private static MyOnlineDeckDetail findOnlineDeckByName(List<MyOnlineDeckDetail> onlineDecks,
                                                           String deckName, String deckType) {
        if (onlineDecks == null || deckName == null) {
            return null;
        }
        for (MyOnlineDeckDetail deck : onlineDecks) {
            if (onlineDeckNameOf(deck.getDeckName()).equals(deckName)
                    && emptyIfNull(deck.getDeckType()).equals(emptyIfNull(deckType))) {
                return deck;
            }
        }
        return null;
    }

    /**
     * 改名 / 换分类（含移动到其它分类）之后的在线备份同步：
     * 先按 ydk 内保存的 deckId 命中云端原记录并覆盖上传新的名字与分类，
     * ydk 没有 deckId 时再按“操作前的名字 + 分类”认领那条记录，
     * 两者都对不上才视作真正的新卡组去申请 deckId。
     * <p>
     * 各入口改完本地卡组就调本方法，可保证同一 deckId 在云端只有一条记录；
     * 漏调或本次失败也不影响下一次 {@link #synchronizeDecks()}（那里同样按 deckId 优先匹配）。
     * 阻塞方法，调用方放到后台线程。
     *
     * @param ydkFiles     操作完成后的 ydk 文件
     * @param oldDeckPaths 与 ydkFiles 一一对应的操作前路径，供 ydk 无 deckId 时按旧名旧分类命中；
     *                     传 null 或元素为 null 时按当前路径的旧名旧分类处理（即只改内容不改名的保存）
     */
    public static void syncDeckIdentityChange(List<File> ydkFiles, List<String> oldDeckPaths) throws IOException {
        if (ydkFiles == null || ydkFiles.isEmpty() || needLogin()) {
            return;
        }
        // 与 synchronizeDecks 串行：两边并发时为同一份 ydk 各自申请一个 deckId，
        // 正好又会裂成两条（与 SYNC_LOCK 原本要防的是同一件事）
        synchronized (SYNC_LOCK) {
            doSyncDeckIdentityChange(ydkFiles, oldDeckPaths);
        }
    }

    private static void doSyncDeckIdentityChange(List<File> ydkFiles, List<String> oldDeckPaths) throws IOException {
        LoginToken loginToken = getLoginData();
        if (loginToken == null) {
            return;
        }
        List<MyOnlineDeckDetail> onlineDecks = new ArrayList<>();
        MyDeckResponse result = getUserDecks(loginToken);
        if (result != null && result.getData() != null) {
            onlineDecks.addAll(result.getData());
        }

        List<MyDeckItem> overwriteDecks = new ArrayList<>();
        List<MyDeckItem> newDecks = new ArrayList<>();
        for (int i = 0; i < ydkFiles.size(); i++) {
            File ydk = ydkFiles.get(i);
            if (ydk == null || !ydk.exists()) {
                continue;
            }
            MyDeckItem item = DeckUtil.getMyDeckItem(ydk);
            String oldPath = (oldDeckPaths != null && i < oldDeckPaths.size()) ? oldDeckPaths.get(i) : null;
            String oldName = oldPath == null ? item.getDeckName() : DeckUtil.deckNameOfPath(oldPath);
            String oldType = oldPath == null ? item.getDeckType() : DeckUtil.deckTypeOfPath(oldPath);

            MyOnlineDeckDetail matched = findOnlineDeckById(onlineDecks, item.getDeckId());
            if (matched == null) {
                matched = findOnlineDeckByName(onlineDecks, oldName, oldType);
            }
            if (matched == null) {
                LogUtil.d(TAG, "云端没有对应记录，作为新卡组上传: " + item.getDeckType() + "/" + item.getDeckName());
                item.setDeckId(null);
                newDecks.add(item);
                continue;
            }
            //命中过的记录从待匹配列表里摘掉，避免另一份本地卡组（deckId 相同的副本）重复认领同一条
            onlineDecks.remove(matched);
            LogUtil.d(TAG, "同一 deckId 覆盖在线备份: " + matched.getDeckId() + " -> "
                    + item.getDeckType() + "/" + item.getDeckName());
            item.setDeckId(matched.getDeckId());
            overwriteDecks.add(item);
        }

        if (!overwriteDecks.isEmpty()) {
            UploadMyDecks(overwriteDecks, loginToken);
            //云端记录的名与分类已改，作废在线备份缓存并重拉，列表不再显示改名前的旧名
            refreshOnlineDeckList();
        }
        if (!newDecks.isEmpty()) {
            requestIdAndPushNewDecks(newDecks, loginToken);
        }
    }

    /**
     * {@link #syncDeckIdentityChange(List, List)} 的异步外壳：未登录直接跳过，失败只记日志
     * （漏掉的同步会在下一次 synchronizeDecks 里按 deckId 补上）。
     */
    public static void syncDeckIdentityChangeAsync(final List<File> ydkFiles, final List<String> oldDeckPaths) {
        if (ydkFiles == null || ydkFiles.isEmpty() || needLogin()) {
            return;
        }
        VUiKit.defer().when(() -> {
            try {
                syncDeckIdentityChange(ydkFiles, oldDeckPaths);
            } catch (Exception e) {
                LogUtil.e(TAG, "同步卡组改名/换分类失败", e);
            }
            return 0;
        });
    }

    /** 单个卡组改名/换分类的便捷入口，oldDeckPath 为改动前的 ydk 路径（可为 null） */
    public static void syncDeckIdentityChangeAsync(File ydkFile, String oldDeckPath) {
        if (ydkFile == null) {
            return;
        }
        syncDeckIdentityChangeAsync(Collections.singletonList(ydkFile),
                Collections.singletonList(oldDeckPath));
    }

    /**
     * 分类改名后的在线备份同步：把云端该分类下的记录逐条改成新分类名，各自沿用原 deckId。
     * <p>
     * ydk 内容直接回传云端现有的一份，不读本地文件：native 侧在目录改名之前就把本方法发了出去，
     * 此时新目录还不存在；也不把整份云端列表一起回传——其余记录的本地路径是按“分类/卡组名”现拼的，
     * 拼不到实体文件会被 {@link #UploadMyDecks} 当成删除，改个分类名反而把别的在线备份删掉。
     * 阻塞方法，调用方放到后台线程。
     */
    public static PushMultiResponse renameOnlineDeckCategory(String oldCategoryName, String newCategoryName) throws IOException {
        if (emptyIfNull(oldCategoryName).isEmpty() || emptyIfNull(newCategoryName).isEmpty()
                || oldCategoryName.equals(newCategoryName) || needLogin()) {
            return null;
        }
        // 同 syncDeckIdentityChange：与双向同步串行，避免两边拉同一份云端列表各自回写
        synchronized (SYNC_LOCK) {
            return doRenameOnlineDeckCategory(oldCategoryName, newCategoryName);
        }
    }

    private static PushMultiResponse doRenameOnlineDeckCategory(String oldCategoryName, String newCategoryName) throws IOException {
        LoginToken loginToken = getLoginData();
        if (loginToken == null) {
            return null;
        }
        MyDeckResponse result = getUserDecks(loginToken);
        if (result == null || result.getData() == null) {
            LogUtil.e(TAG, "renameOnlineDeckCategory 取在线卡组列表失败");
            return null;
        }
        List<PushMultiDeck.DeckData> dataList = new ArrayList<>();
        for (MyOnlineDeckDetail deck : result.getData()) {
            if (!oldCategoryName.equals(deck.getDeckType())) {
                continue;
            }
            PushMultiDeck.DeckData data = new PushMultiDeck.DeckData();
            data.setDeckId(deck.getDeckId());
            data.setDeckName(deck.getDeckName());
            data.setDeckType(newCategoryName);
            data.setDeckCoverCard1(deck.getDeckCoverCard1());
            data.setDeckUpdateTime(deck.getDeckUpdateDate());
            data.setDeckYdk(deck.getDeckYdk());
            data.setDelete(false);
            dataList.add(data);
            LogUtil.d(TAG, "分类改名同步: deckId=" + deck.getDeckId() + " ["
                    + oldCategoryName + "] -> [" + newCategoryName + "]");
        }
        if (dataList.isEmpty()) {
            LogUtil.d(TAG, "云端没有分类为 [" + oldCategoryName + "] 的卡组，无需同步");
            return null;
        }
        PushMultiResponse pushResult = pushMultiDecks(dataList, loginToken);
        if (pushResult != null) {
            refreshOnlineDeckList();
        }
        return pushResult;
    }

    /** {@link #renameOnlineDeckCategory} 的异步外壳：未登录跳过，失败只记日志 */
    public static void renameOnlineDeckCategoryAsync(final String oldCategoryName, final String newCategoryName) {
        if (needLogin()) {
            return;
        }
        VUiKit.defer().when(() -> {
            try {
                renameOnlineDeckCategory(oldCategoryName, newCategoryName);
            } catch (Exception e) {
                LogUtil.e(TAG, "同步分类改名失败", e);
            }
            return 0;
        });
    }

    /**
     * 分类改名的完整同步（本地目录已改完的情况）：先按 ydk 内 deckId 把本地卡组的分类
     * （连同卡组名与内容）覆盖上云，再清扫仍以旧分类名存在的云端记录——即本地没有对应
     * ydk、尚未下载的那部分——让它们跟着改名。
     * <p>
     * 两步顺序不能倒：先清扫后上传本地时，清扫会把改名前的旧卡组名按云端当值回写，
     * 反而盖掉本地刚推上去的新名。
     */
    public static void syncCategoryRename(List<File> ydkFiles, List<String> oldDeckPaths,
                                          String oldCategoryName, String newCategoryName) throws IOException {
        syncDeckIdentityChange(ydkFiles, oldDeckPaths);
        renameOnlineDeckCategory(oldCategoryName, newCategoryName);
    }

    /** {@link #syncCategoryRename} 的异步外壳：未登录跳过，失败只记日志 */
    public static void syncCategoryRenameAsync(final List<File> ydkFiles, final List<String> oldDeckPaths,
                                               final String oldCategoryName, final String newCategoryName) {
        if (needLogin()) {
            return;
        }
        VUiKit.defer().when(() -> {
            try {
                syncCategoryRename(ydkFiles, oldDeckPaths, oldCategoryName, newCategoryName);
            } catch (Exception e) {
                LogUtil.e(TAG, "同步分类改名失败", e);
            }
            return 0;
        });
    }

    /** 卡组双向同步互斥锁：打开卡组管理页与在线备份页登录后都会触发同步，
     *  并发执行会对共享缓存 getOriginalData() 同时写入、并可能为同一本地卡组
     *  重复申请 deckId，故统一串行化 */
    private static final Object SYNC_LOCK = new Object();

    public static void synchronizeDecks() throws IOException {
        synchronized (SYNC_LOCK) {
            doSynchronizeDecks();
        }
    }

    private static void doSynchronizeDecks() throws IOException {
        // 检查用户是否登录
        LoginToken loginToken = DeckSquareApiUtil.getLoginData();
        if (loginToken == null) {
            return;
        }

        // 获取本地卡组列表
        List<MyDeckItem> localDecks = DeckUtil.getMyDeckItems();
        // 获取在线卡组列表
        MyDeckResponse onlineDecksResponse = DeckSquareApiUtil.getUserDecks(loginToken);
        if (onlineDecksResponse == null || onlineDecksResponse.getData() == null) {
            LogUtil.e(TAG, "load my online decks failed!");
            return;
        }
        List<MyOnlineDeckDetail> onlineDecks = onlineDecksResponse.getData();

        // 缓存原始在线卡组：写操作切主线程执行（见 updateOriginalDataCache），
        // 避免与列表 UI 的遍历读取并发；传入时即复制快照，后续移除不影响缓存
        updateOriginalDataCache(onlineDecks);

        // 遍历本地卡组与云备份卡组，过滤差异项（使用迭代器避免ConcurrentModificationException）
        List<MyDeckItem> syncUploadDecks = new ArrayList<>();
        List<MyOnlineDeckDetail> downloadDecks = new ArrayList<>();

        // 1. 使用本地卡组的迭代器遍历（支持安全删除）
        Iterator<MyDeckItem> localIterator = localDecks.iterator();
        while (localIterator.hasNext()) {
            MyDeckItem localDeck = localIterator.next();
            // 预处理本地卡组
            String localDeckName = onlineDeckNameOf(localDeck.getDeckName());
            localDeck.setDeckName(localDeckName);
            localDeck.setDeckCoverCard1(DeckUtil.getFirstCardCode(localDeck.getDeckPath()));
            localDeck.setDelete(false);

            // 先按 ydk 里保存的 deckId 认记录：本地改了名或换了分类，命中的仍是同一条云端记录，
            // 覆盖上传时一并把云端的卡组名与分类改掉，不会因“名字对不上”另建一条新卡组
            MyOnlineDeckDetail matched = findOnlineDeckById(onlineDecks, localDeck.getDeckId());
            if (matched == null) {
                // 没有 deckId 的老卡组（外部 ydk、手拷的 ydk）才按同名同分类兜底
                matched = findOnlineDeckByName(onlineDecks, localDeckName, localDeck.getDeckType());
            }
            if (matched == null) {
                // 云端没有对应记录：保留在 localDecks 中，后续作为新卡组申请 deckId 上传
                continue;
            }
            //一律以本地内容为准，沿用命中的 deckId 覆盖上传。不再因“在线版本较新”下载覆盖本地：
            //云端旧内容会吞掉刚改名的本地卡组，造成本地内容丢失
            LogUtil.d(TAG, localDeckName + ": 命中在线备份 deckId=" + matched.getDeckId()
                    + "，以本地内容覆盖（本地分类 [" + localDeck.getDeckType() + "]）");
            localDeck.setDeckId(matched.getDeckId());
            syncUploadDecks.add(localDeck);
            onlineDecks.remove(matched);
            localIterator.remove();
        }

        if (!syncUploadDecks.isEmpty()) {
            UploadMyDecks(syncUploadDecks, loginToken);
        }
        // 剩余的本地卡组都是新增卡组（本地独有，需要上传）
        if (!localDecks.isEmpty()) {
            requestIdAndPushNewDecks(localDecks, loginToken);
        }

        // 剩余的在线卡组都是云端独有，需要下载
        for (MyOnlineDeckDetail onlineDeck : onlineDecks) {
            downloadDecks.add(onlineDeck);
        }

        // 下载所有需要更新的卡组
        for (MyOnlineDeckDetail onlineDeck : downloadDecks) {
            // 确保文件名包含.ydk 扩展名
            String fileName = onlineDeck.getDeckName();
            if (!fileName.toLowerCase().endsWith(Constants.YDK_FILE_EX)) {
                fileName += Constants.YDK_FILE_EX;
            }

            String fileFullPath = AppsSettings.get().getDeckDir() + "/" + fileName;
            if (!onlineDeck.getDeckType().equals(""))
                fileFullPath = AppsSettings.get().getDeckDir() + "/" + onlineDeck.getDeckType() + "/" + fileName;

            // 保存在线卡组到本地
            boolean saved = DeckUtil.saveFileToPath(fileFullPath, onlineDeck.getDeckYdk(), onlineDeck.getDeckUpdateDate());
            if (!saved) {
                LogUtil.e(TAG, "synchronizeDecks 保存失败！的 云备份卡组: " + fileFullPath);
            } else {
                LogUtil.d(TAG, "synchronizeDecks 保存成功√的 云备份卡组: " + fileFullPath);
            }
        }
    }

    /**
     * 把在线卡组列表写入共享缓存：写操作必须切到主线程执行，避免与列表 UI 的
     * 遍历读取并发（ArrayList 非线程安全）。后台线程调用时等待主线程写入完成
     * 后再返回，保证同步结束后调用方在主线程刷新列表能读到最新缓存。
     *
     * @param onlineDecks 在线卡组列表：方法内先复制快照，调用方随后对原列表的
     *                    移除操作不会影响缓存内容
     */
    private static void updateOriginalDataCache(List<MyOnlineDeckDetail> onlineDecks) {
        final List<MyOnlineDeckDetail> snapshot = new ArrayList<>(onlineDecks);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyOriginalDataCache(snapshot);
            return;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        VUiKit.post(() -> {
            try {
                applyOriginalDataCache(snapshot);
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) {
                LogUtil.w(TAG, "updateOriginalDataCache timeout: 主线程繁忙，缓存将在下次刷新时重建");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 主线程内替换缓存内容（仅由 {@link #updateOriginalDataCache} 调用） */
    private static void applyOriginalDataCache(List<MyOnlineDeckDetail> decks) {
        List<MyOnlineDeckDetail> cache = ORIGINAL_DATA;
        cache.clear();
        cache.addAll(decks);
    }

    /**
     * 本地删除卡组时立即同步在线备份列表里对应卡组的删除显示样式（卡盒变黑、隐藏操作键等）：
     * 不等网络删除返回，先在共享缓存里把命中的在线备份记录标为已删除并通知列表重建；
     * 删除结果以在线备份列表重新刷新（DeckManageDialog 重新显示/下拉刷新）时的服务器数据为准。
     */
    public static void markOnlineDecksDeletedStyle(List<DeckFile> deckFileList) {
        if (deckFileList == null || deckFileList.isEmpty()) {
            return;
        }
        final List<DeckFile> snapshot = new ArrayList<>(deckFileList);
        Runnable task = () -> {
            List<MyOnlineDeckDetail> onlineDecks = ORIGINAL_DATA;
            boolean changed = false;
            for (DeckFile deckFile : snapshot) {
                if (deckFile == null) {
                    continue;
                }
                String deckId = deckFile.getDeckId();
                String name = onlineDeckNameOf(deckFile.getName());
                File localFile = deckFile.getPathFile();
                String typeName = localFile != null
                        ? DeckUtil.deckTypeOfPath(localFile.getAbsolutePath())
                        : emptyIfNull(deckFile.getTypeName());
                for (MyOnlineDeckDetail onlineDeck : onlineDecks) {
                    boolean matched = false;
                    if (deckId != null && !deckId.isEmpty()
                            && deckId.equals(onlineDeck.getDeckId())) {
                        matched = true;
                    } else if (!name.isEmpty()
                            && onlineDeckNameOf(onlineDeck.getDeckName()).equals(name)
                            && emptyIfNull(onlineDeck.getDeckType()).equals(typeName)) {
                        matched = true;
                    }
                    if (matched) {
                        if (!onlineDeck.isDelete()) {
                            onlineDeck.setDelete(true);
                            changed = true;
                        }
                        break;
                    }
                }
            }
            if (changed) {
                EventBus.getDefault().post(new DeckDeleteEvent());
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            VUiKit.post(task);
        }
    }

    public static void deleteDecks(List<DeckFile> deckFileList) {
        if (deckFileList == null || deckFileList.isEmpty()) {
            LogUtil.w(TAG, "尝试删除卡组但列表为空");
            return;
        }
        // 本地卡组删除先同步在线备份列表里的删除显示样式，不等网络往返
        markOnlineDecksDeletedStyle(deckFileList);

        String serverToken = SharedPreferenceUtil.getServerToken();
        if (serverToken == null) {
            LogUtil.w(TAG, "服务器 Token 无效，无法执行删除操作");
            return;
        }

        LoginToken loginToken = new LoginToken(
                SharedPreferenceUtil.getServerUserId(),
                serverToken
        );

        VUiKit.defer().when(() -> {
            // 与双向同步/改名同步串行：两边同时拉同一份云端列表各自回写会互相覆盖
            synchronized (SYNC_LOCK) {
                //不发刷新事件清掉本地刚标好的删除样式，交给在线备份列表重新显示/下拉刷新时向服务器同步
                pushDeckDeletes(deckFileList, loginToken);
                return true;
            }
        }).fail((e) -> {
            LogUtil.e(TAG, "删除卡组失败!", e);
        }).done((result) -> {
            LogUtil.d(TAG, "卡组删除同步完成");
        });
    }
    
    /**
     * 分类删除的完整同步：先按 ydk 内 deckId 精确删掉这些卡组对应的云端记录，再清扫该分类下
     * 仍存在的云端记录（本地从未下载过的那部分）。
     * <p>
     * 少了第二步，玩家删掉的分类会在下一次同步被连目录一起重建回来（saveFileToPath 会 mkdirs），
     * 表现为“删了又长回来”。ydkFiles 必须在磁盘目录被删之前构造，deckId 是从 ydk 里读的。
     * 未登录时内部直接跳过。
     */
    public static void syncCategoryDeleteAsync(final List<DeckFile> ydkFiles, final String categoryName) {
        if (emptyIfNull(categoryName).isEmpty() || SharedPreferenceUtil.getServerToken() == null) {
            LogUtil.w(TAG, "分类名为空或未登录，跳过分类删除同步");
            return;
        }
        LoginToken loginToken = new LoginToken(
                SharedPreferenceUtil.getServerUserId(),
                SharedPreferenceUtil.getServerToken()
        );
        VUiKit.defer().when(() -> {
            synchronized (SYNC_LOCK) {
                boolean deleted = pushDeckDeletes(ydkFiles, loginToken);
                boolean swept = pushOnlineDeckCategoryDeletes(categoryName, loginToken);
                if (deleted || swept) {
                    refreshOnlineDeckList();
                }
                return deleted || swept;
            }
        }).fail((e) -> {
            LogUtil.e(TAG, "删除分类失败!", e);
        }).done((result) -> {
            LogUtil.d(TAG, "分类删除同步完成: " + categoryName);
        });
    }
    
    /**
     * 把待删除的本地卡组对到云端记录上并回传删除（阻塞方法，调用方需已持有 {@link #SYNC_LOCK}）。
     * <p>
     * 只回传被标记删除的记录：旧写法把整份云端列表（DeckUtil.toDeckItemList）一起上传，
     * 其余记录的本地路径是按“分类/卡组名”现拼的，拼不到实体文件（云端独有尚未下载、
     * 本地已改名或换了分类）会被 UploadMyDecks 当成删除，删一个卡组连带误删别的在线备份。
     *
     * @return 是否真的发出了删除请求（一条都没匹配到时返回 false）
     */
    private static boolean pushDeckDeletes(List<DeckFile> deckFileList, LoginToken loginToken) throws IOException {
        if (deckFileList == null || deckFileList.isEmpty()) {
            return false;
        }
        MyDeckResponse result = DeckSquareApiUtil.getUserDecks(loginToken);
        if (result == null || result.getData() == null) {
            throw new RuntimeException("获取用户卡组信息失败");
        }
    
        List<MyOnlineDeckDetail> onlineDecks = result.getData();
    
        List<DeckFile> validDeckFiles = deckFileList.stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toList());
    
        List<MyOnlineDeckDetail> matchedDecks = new ArrayList<>();
    
        for (DeckFile deleteDeckFile : validDeckFiles) {
            String deckId = deleteDeckFile.getDeckId();
            String name = onlineDeckNameOf(deleteDeckFile.getName());
            //本地卡组按所在目录名推分类（未分类为空串），与云端存的 deckType 同一口径；
            //getDeckTypeName 返回的是界面显示名，对不上服务端
            File localFile = deleteDeckFile.getPathFile();
            String typeName = localFile != null
                    ? DeckUtil.deckTypeOfPath(localFile.getAbsolutePath())
                    : deleteDeckFile.getTypeName();
    
            LogUtil.d(TAG, "准备删除卡组：deckId=" + deckId + ", " + typeName + "/" + name);
    
            MyOnlineDeckDetail target = findOnlineDeckById(onlineDecks, deckId);
            if (target == null && !name.isEmpty()) {
                // ydk 里没有 deckId 的老卡组才按名字 + 分类兜底（空名不参与匹配，否则会错删无名记录）
                target = findOnlineDeckByName(onlineDecks, name, typeName);
            }
            if (target == null) {
                LogUtil.d(TAG, "云端没有对应记录，跳过删除：" + typeName + "/" + name);
                continue;
            }
            target.setDelete(true);
            deleteDeckFile.setDeckId(target.getDeckId());
            //命中即从待匹配列表摘掉，避免另一份本地卡组重复认领同一条记录
            onlineDecks.remove(target);
            matchedDecks.add(target);
            LogUtil.d(TAG, "匹配到在线卡组，标记为删除：deckId=" + target.getDeckId());
        }
    
        if (matchedDecks.isEmpty()) {
            LogUtil.d(TAG, "没有需要删除的在线卡组，不回传任何记录");
            return false;
        }
    
        UploadMyDecks(DeckUtil.toDeckItemList(matchedDecks), loginToken);
        return true;
    }
    
    /**
     * 清扫云端仍挂在某个分类下的记录（本地没有对应 ydk、尚未下载的那部分）并回传删除（阻塞方法，
     * 调用方需已持有 {@link #SYNC_LOCK}）。重复标记服务端幂等。
     *
     * @return 是否真的发出了删除请求
     */
    private static boolean pushOnlineDeckCategoryDeletes(String categoryName, LoginToken loginToken) throws IOException {
        MyDeckResponse result = getUserDecks(loginToken);
        if (result == null || result.getData() == null) {
            LogUtil.e(TAG, "pushOnlineDeckCategoryDeletes 取在线卡组列表失败");
            return false;
        }
        List<MyOnlineDeckDetail> rest = new ArrayList<>();
        for (MyOnlineDeckDetail deck : result.getData()) {
            if (categoryName.equals(deck.getDeckType())) {
                deck.setDelete(true);
                rest.add(deck);
            }
        }
        if (rest.isEmpty()) {
            LogUtil.d(TAG, "云端没有分类为 [" + categoryName + "] 的残留记录");
            return false;
        }
        LogUtil.d(TAG, "清扫分类 [" + categoryName + "] 下的云端残留记录 " + rest.size() + " 条");
        UploadMyDecks(DeckUtil.toDeckItemList(rest), loginToken);
        return true;
    }

}