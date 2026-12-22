package cn.garymb.ygomobile.utils;

import android.content.res.AssetManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;

import cn.garymb.ygomobile.App;
import cn.garymb.ygomobile.Constants;

/**
 * 残局工具类
 * 负责读取和解析残局lua文件
 */
public class PuzzleUtil {
    private static final String TAG = "PuzzleUtil";
    private static final String LUA_EXT = ".lua";

    /**
     * 残局信息数据类
     */
    public static class PuzzleInfo {
        public String fileName;      // 文件名（不含扩展名）
        public String filePath;      // 完整路径（实体文件或 /assets/… 虚拟路径）
        public String description;   // 从lua文件中读取的描述文字

        public PuzzleInfo(String fileName, String filePath, String description) {
            this.fileName = fileName;
            this.filePath = filePath;
            this.description = description;
        }

        @Override
        public String toString() {
            return fileName;
        }
    }

    /**
     * 读取指定目录下的所有残局lua文件
     *
     * @param singleDir 残局文件夹路径
     * @return 残局信息列表，按文件名排序
     */
    public static List<PuzzleInfo> loadPuzzleFiles(File singleDir) {
        List<PuzzleInfo> puzzleList = new ArrayList<>();

        if (!singleDir.exists() || !singleDir.isDirectory()) {
            Log.w(TAG, "Single mode directory not found: " + singleDir.getAbsolutePath());
            return puzzleList;
        }

        File[] luaFiles = singleDir.listFiles((dir, name) -> name.endsWith(LUA_EXT));
        if (luaFiles == null || luaFiles.length == 0) {
            Log.w(TAG, "No puzzle files found in: " + singleDir.getAbsolutePath());
            return puzzleList;
        }

        for (File file : luaFiles) {
            String fileName = file.getName();
            String displayName = fileName.replace(LUA_EXT, "");
            String description = readLuaDescription(file);

            PuzzleInfo puzzle = new PuzzleInfo(displayName, file.getAbsolutePath(), description);
            puzzleList.add(puzzle);
        }

        // 按文件名排序
        Collections.sort(puzzleList, (a, b) -> a.fileName.compareToIgnoreCase(b.fileName));

        Log.i(TAG, "Loaded " + puzzleList.size() + " puzzle files");
        return puzzleList;
    }

    /**
     * 从 APK assets 目录列出残局 lua 文件（用户确认：files/ygocore/single 不再拷贝，
     * 新 UI 优先列当前资料语言对应的 asset 目录）。
     * <p>assetDir 为 assets 内相对路径（不带 {@link DeckUtil#ASSET_PATH_PREFIX} 前缀），
     * 例如 {@link ocgcore.MultiLangData#assetSinglePrefix()} 返回的 {@code data/single} 或
     * {@code en/data/single}；返回的 {@link PuzzleInfo#filePath} 为对应的 asset 虚拟路径，
     * 下游交给 {@link DeckUtil#openYdk(String)} 同机制的读取入口即可。
     *
     * @return asset 不存在或无 lua 时返回空列表
     */
    public static List<PuzzleInfo> loadPuzzleFilesFromAssets(String assetDir) {
        List<PuzzleInfo> puzzleList = new ArrayList<>();
        App app = App.get();
        if (app == null || assetDir == null || assetDir.isEmpty()) {
            return puzzleList;
        }
        AssetManager am = app.getAssets();
        String[] names;
        try {
            names = am.list(assetDir);
        } catch (Exception e) {
            Log.w(TAG, "list asset single failed: " + assetDir, e);
            return puzzleList;
        }
        if (names == null || names.length == 0) {
            Log.w(TAG, "no asset single lua found in: " + assetDir);
            return puzzleList;
        }
        String sep = assetDir.endsWith("/") ? "" : "/";
        for (String name : names) {
            if (name == null || !name.toLowerCase(java.util.Locale.US).endsWith(LUA_EXT)) {
                continue;
            }
            String virtual = DeckUtil.assetVirtualPath(assetDir + sep + name);
            String displayName = name.substring(0, name.length() - LUA_EXT.length());
            String description = readLuaDescriptionFromAsset(assetDir + sep + name);
            puzzleList.add(new PuzzleInfo(displayName, virtual, description));
        }
        Collections.sort(puzzleList, (a, b) -> a.fileName.compareToIgnoreCase(b.fileName));
        Log.i(TAG, "Loaded " + puzzleList.size() + " asset puzzle files from " + assetDir);
        return puzzleList;
    }

    /**
     * 清理旧版自动复制到本地 single/ 的内置残局副本：旧版会把当前语言内置残局拷到本地，
     * 升级后切换资料语言时旧语言副本会被误当作玩家自建残局混入列表。这里只删除与 APK
     * 内置中/英残局文件内容完全一致的本地文件，用户修改过或自行放入的 lua 保留。
     */
    public static void cleanupLegacyBuiltInCopies(File singleDir) {
        if (singleDir == null || !singleDir.isDirectory()) return;
        File[] locals = singleDir.listFiles((dir, name) ->
                name.toLowerCase(java.util.Locale.US).endsWith(LUA_EXT));
        if (locals == null || locals.length == 0) return;
        App app = App.get();
        if (app == null) return;
        AssetManager am = app.getAssets();
        Set<String> builtInSignatures = new HashSet<>();
        String[] assetDirs = {
                Constants.ASSETS_PATH + Constants.CORE_SINGLE_PATH,
                Constants.ASSETS_EN + Constants.ASSETS_PATH + Constants.CORE_SINGLE_PATH
        };
        for (String dir : assetDirs) {
            String[] names;
            try {
                names = am.list(dir);
            } catch (IOException e) {
                Log.w(TAG, "list legacy built-in single failed: " + dir, e);
                continue;
            }
            if (names == null) continue;
            String base = dir.endsWith("/") ? dir : dir + "/";
            for (String name : names) {
                if (name == null || !name.toLowerCase(java.util.Locale.US).endsWith(LUA_EXT)) continue;
                String sig = assetSignature(am, base + name);
                if (sig != null) builtInSignatures.add(sig);
            }
        }
        if (builtInSignatures.isEmpty()) return;
        int removed = 0;
        for (File local : locals) {
            String sig = fileSignature(local);
            if (sig != null && builtInSignatures.contains(sig)) {
                if (local.delete()) {
                    removed++;
                    Log.i(TAG, "回收旧版内置残局副本: " + local.getAbsolutePath());
                }
            }
        }
        if (removed > 0) {
            Log.i(TAG, "清理旧版内置残局副本 " + removed + " 个");
        }
    }

    private static String assetSignature(AssetManager am, String assetPath) {
        try (InputStream in = am.open(assetPath)) {
            return streamSignature(in);
        } catch (Exception e) {
            return null;
        }
    }

    private static String fileSignature(File file) {
        if (file == null || !file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            return streamSignature(in);
        } catch (IOException e) {
            return null;
        }
    }

    private static String streamSignature(InputStream in) throws IOException {
        CRC32 crc = new CRC32();
        byte[] buf = new byte[8192];
        long len = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            crc.update(buf, 0, n);
            len += n;
        }
        return len + ":" + Long.toHexString(crc.getValue());
    }

    /**
     * 合并残局列表：APK assets 内置残局（assetDir）+ 本地 files/ygocore/single 中玩家自行放入的 lua。
     * 同名项仅保留 asset 条目（与 native scriptReader asset 优先、本地兜底的加载顺序一致），避免列表重复。
     */
    public static List<PuzzleInfo> loadAllPuzzleFiles(String assetDir, File singleDir) {
        List<PuzzleInfo> puzzleList = loadPuzzleFilesFromAssets(assetDir);
        List<PuzzleInfo> localList = loadPuzzleFiles(singleDir);
        if (localList.isEmpty()) {
            return puzzleList;
        }
        for (PuzzleInfo local : localList) {
            boolean duplicate = false;
            for (PuzzleInfo existing : puzzleList) {
                if (existing.fileName.equals(local.fileName)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                puzzleList.add(local);
            }
        }
        Collections.sort(puzzleList, (a, b) -> a.fileName.compareToIgnoreCase(b.fileName));
        Log.i(TAG, "Loaded " + puzzleList.size() + " puzzle files (assets + local)");
        return puzzleList;
    }

    /**
     * 从 lua 文件（实体或 asset）中读取 --[[message ... ]] 内的描述文字，保留换行。
     * 优先取 asset 目录下的同名文件（与新 UI 列表一致），失败后退回实体路径
     */
    public static String readLuaDescriptionEither(String pathOrVirtual) {
        if (pathOrVirtual == null || pathOrVirtual.isEmpty()) return "";
        if (DeckUtil.isAssetVirtualPath(pathOrVirtual)) {
            return readLuaDescriptionFromAsset(DeckUtil.assetPathOf(pathOrVirtual));
        }
        return readLuaDescription(new File(pathOrVirtual));
    }

    /** 从 asset 流式读取 --[[message ... ]]，失败时返回空串 */
    private static String readLuaDescriptionFromAsset(String assetPath) {
        App app = App.get();
        if (app == null) return "";
        try (InputStream in = app.getAssets().open(assetPath);
             BufferedReader reader = new BufferedReader(
                     new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return parseLuaMessage(reader);
        } catch (Exception e) {
            Log.w(TAG, "Failed to read asset lua description: " + assetPath, e);
            return "";
        }
    }

    /**
     * 从 lua文件中读取--[[message ... ]]中的描述文字，保留换行
     *
     * @param luaFile lua文件
     * @return 描述文字，如果未找到则返回空字符串
     */
    public static String readLuaDescription(File luaFile) {
        if (luaFile == null || !luaFile.isFile()) return "";
        try (BufferedReader reader = new BufferedReader(new FileReader(luaFile))) {
            return parseLuaMessage(reader);
        } catch (Exception e) {
            Log.w(TAG, "Failed to read lua description: " + luaFile.getName(), e);
            return "";
        }
    }

    /** --[[message ... ]] 行解析主体（实体文件与 asset 共用） */
    private static String parseLuaMessage(BufferedReader reader) throws Exception {
        StringBuilder message = new StringBuilder();
        boolean inMessage = false;
        String line;
        while ((line = reader.readLine()) != null) {
            // 查找 --[[message 开头
            if (line.startsWith("--[[message")) {
                // 检查是否在同一行结束
                if (line.length() <= 13) {
                    // --[[message]] 或 --[[message 单独一行
                    inMessage = true;
                    continue;
                } else {
                    // --[[message xxxxx]] 在同一行
                    int end = line.indexOf("]]", 11);
                    if (end > 11) {
                        message.append(line.substring(12, end).trim());
                        break;
                    } else {
                        // 只有开始标记，没有结束标记
                        inMessage = true;
                        message.append(line.substring(12).trim());
                        continue;
                    }
                }
            }

            // 在message块内
            if (inMessage) {
                // 查找结束标记 ]]
                if (line.startsWith("]]")) {
                    break;
                }
                // 保留每一行的内容，并在末尾添加换行符
                if (message.length() > 0) {
                    message.append("\n");
                }
                message.append(line.trim());
            }
        }
        return message.toString().trim();
    }
}