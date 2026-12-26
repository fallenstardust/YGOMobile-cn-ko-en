package cn.garymb.ygomobile.utils;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.Constants;

/**
 * 卡组选择器工具类
 * 负责读取本地 deck 文件夹下的卡组文件，以及 APK assets 内的人机卡组目录（data/windbot/Decks）
 */
public class DeckSelectorUtil {
    private static final String TAG = "DeckSelectorUtil";

    /**
     * 卡组分类信息
     */
    public static class DeckCategory {
        public String categoryName;      // 分类名称（子文件夹名）
        public List<DeckItem> deckList;  // 该分类下的卡组列表

        public DeckCategory(String categoryName) {
            this.categoryName = categoryName;
            this.deckList = new ArrayList<>();
        }
    }

    /**
     * 卡组项信息
     */
    public static class DeckItem {
        public String deckName;          // 卡组文件名（不含扩展名）
        public String deckPath;          // 完整路径

        public DeckItem(String deckName, String deckPath) {
            this.deckName = deckName;
            this.deckPath = deckPath;
        }

        @Override
        public String toString() {
            return deckName;
        }
    }

    /**
     * 读取指定目录下的所有卡组文件和分类
     *
     * @param rootDir 根目录（如 deck 或 windbot/Decks）
     * @return 卡组分类列表
     */
    public static List<DeckCategory> loadDeckCategories(File rootDir) {
        List<DeckCategory> categories = new ArrayList<>();

        String rootPath = rootDir.getAbsolutePath();
        if (DeckUtil.isAssetVirtualPath(rootPath)) {
            return loadAssetDeckCategories(rootPath);
        }

        if (!rootDir.exists() || !rootDir.isDirectory()) {
            Log.w(TAG, "Deck directory not found: " + rootDir.getAbsolutePath());
            return categories;
        }

        File[] files = rootDir.listFiles();
        if (files == null || files.length == 0) {
            Log.w(TAG, "No files in deck directory: " + rootDir.getAbsolutePath());
            return categories;
        }

        // 未分类卡组（直接在根目录的ydk文件）
        DeckCategory uncategorized = new DeckCategory("未分类卡组");

        for (File file : files) {
            if (file.isDirectory()) {
                // 子文件夹作为分类
                DeckCategory category = new DeckCategory(file.getName());
                loadDecksFromDirectory(file, category.deckList);
                categories.add(category);
            } else if (file.getName().toLowerCase().endsWith(".ydk")) {
                // 根目录的ydk文件归为未分类
                String deckName = file.getName().replace(".ydk", "");
                uncategorized.deckList.add(new DeckItem(deckName, file.getAbsolutePath()));
            }
        }

        // 未分类卡组始终添加到列表最前面（即使为空也显示）
        Collections.sort(uncategorized.deckList, (a, b) ->
            a.deckName.compareToIgnoreCase(b.deckName));
        categories.add(0, uncategorized);

        // 按分类名排序（"未分类卡组"始终在最前）
        if (categories.size() > 1) {
            List<DeckCategory> rest = categories.subList(1, categories.size());
            rest.sort((a, b) -> a.categoryName.compareToIgnoreCase(b.categoryName));
        }

        Log.i(TAG, "Loaded " + categories.size() + " deck categories from " + rootDir.getAbsolutePath());
        return categories;
    }

    /**
     * 将指定目录下的ydk文件直接加载为单个分类（不递归子目录），
     * 用于"卡包展示"这类"目录即分类"的场景
     *
     * @param dir          目录
     * @param categoryName 分类显示名
     * @return 卡组分类
     */
    public static DeckCategory loadSingleCategory(File dir, String categoryName) {
        DeckCategory category = new DeckCategory(categoryName);
        loadDecksFromDirectory(dir, category.deckList);
        return category;
    }

    /**
     * 从指定目录加载所有ydk文件
     *
     * @param dir       目录
     * @param deckList  存储结果的列表
     */
    private static void loadDecksFromDirectory(File dir, List<DeckItem> deckList) {
        String dirPath = dir.getAbsolutePath();
        if (DeckUtil.isAssetVirtualPath(dirPath)) {
            loadAssetDecksFromDirectory(dirPath, deckList);
            return;
        }
        File[] files = dir.listFiles();
        if (files == null) return;

        for (File file : files) {
            if (file.isFile() && file.getName().toLowerCase().endsWith(".ydk")) {
                String deckName = file.getName().replace(".ydk", "");
                deckList.add(new DeckItem(deckName, file.getAbsolutePath()));
            }
        }

        // 按文件名排序
        deckList.sort((a, b) -> a.deckName.compareToIgnoreCase(b.deckName));
    }

    /** 从 assets 内虚拟目录（如 /assets/data/windbot/Decks）加载全部 ydk 文件 */
    private static void loadAssetDecksFromDirectory(String virtualDir, List<DeckItem> deckList) {
        App app = App.get();
        if (app == null) return;
        String assetDir = DeckUtil.assetPathOf(virtualDir);
        String[] names;
        try {
            names = app.getAssets().list(assetDir);
        } catch (IOException e) {
            Log.w(TAG, "Asset deck directory not found: " + assetDir, e);
            return;
        }
        if (names == null) return;
        String sep = assetDir.endsWith("/") ? "" : "/";
        for (String name : names) {
            if (name != null && name.toLowerCase(Locale.ROOT).endsWith(Constants.YDK_FILE_EX)) {
                String deckName = name.substring(0, name.length() - Constants.YDK_FILE_EX.length());
                deckList.add(new DeckItem(deckName, DeckUtil.assetVirtualPath(assetDir + sep + name)));
            }
        }
        deckList.sort((a, b) -> a.deckName.compareToIgnoreCase(b.deckName));
    }

    /** 从 assets 内虚拟目录构建卡组分类（子目录作分类，根目录 ydk 归入“未分类卡组”） */
    private static List<DeckCategory> loadAssetDeckCategories(String virtualDir) {
        List<DeckCategory> categories = new ArrayList<>();
        App app = App.get();
        if (app == null) return categories;
        String assetDir = DeckUtil.assetPathOf(virtualDir);
        String[] entries;
        try {
            entries = app.getAssets().list(assetDir);
        } catch (IOException e) {
            Log.w(TAG, "Asset deck directory not found: " + assetDir, e);
            return categories;
        }
        if (entries == null || entries.length == 0) {
            return categories;
        }

        DeckCategory uncategorized = new DeckCategory("未分类卡组");
        String sep = assetDir.endsWith("/") ? "" : "/";
        for (String entry : entries) {
            if (entry == null) continue;
            String entryAsset = assetDir + sep + entry;
            if (entry.toLowerCase(Locale.ROOT).endsWith(Constants.YDK_FILE_EX)) {
                String deckName = entry.substring(0, entry.length() - Constants.YDK_FILE_EX.length());
                uncategorized.deckList.add(new DeckItem(deckName,
                        DeckUtil.assetVirtualPath(entryAsset)));
            } else {
                // assets 子目录作为分类
                List<DeckItem> subDecks = new ArrayList<>();
                loadAssetDecksFromDirectory(DeckUtil.assetVirtualPath(entryAsset), subDecks);
                if (!subDecks.isEmpty()) {
                    DeckCategory category = new DeckCategory(entry);
                    category.deckList.addAll(subDecks);
                    categories.add(category);
                }
            }
        }
        Collections.sort(uncategorized.deckList, (a, b) ->
                a.deckName.compareToIgnoreCase(b.deckName));
        categories.add(0, uncategorized);
        if (categories.size() > 1) {
            List<DeckCategory> rest = categories.subList(1, categories.size());
            rest.sort((a, b) -> a.categoryName.compareToIgnoreCase(b.categoryName));
        }
        Log.i(TAG, "Loaded " + categories.size() + " deck categories from assets " + assetDir);
        return categories;
    }
}