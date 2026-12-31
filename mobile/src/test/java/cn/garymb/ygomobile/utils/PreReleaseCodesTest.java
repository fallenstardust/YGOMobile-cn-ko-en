package cn.garymb.ygomobile.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/** 存在本机的在线对照表条目：只存与内置不同的，每次由最新的在线对照表取代 */
public class PreReleaseCodesTest {
    private static final int A = 101399001, B = 91448779, X = 101399002, Y = 27937428, Z = 100274001, W = 89974735;

    private static Map<Integer, Integer> map(int... codes) {
        Map<Integer, Integer> result = new HashMap<>();
        for (int i = 0; i < codes.length; i += 2) {
            result.put(codes[i], codes[i + 1]);
        }
        return result;
    }

    /** 下载到 online 之后，下次启动时的对照表 */
    private static Map<Integer, Integer> restarted(Map<Integer, Integer> builtIn, Map<Integer, Integer> online) {
        return PreReleaseCodes.withSaved(builtIn, PreReleaseCodes.toSave(builtIn, online));
    }

    @Test
    public void onlyWhatTheAppDoesNotHaveIsSaved() {
        assertEquals(X + "=" + Y, PreReleaseCodes.toSave(map(A, B), map(A, B, X, Y)));
        assertEquals("the app was updated", "", PreReleaseCodes.toSave(map(A, B, X, Y), map(A, B, X, Y)));
        assertEquals(map(A, B, X, Y), restarted(map(A, B), map(X, Y)));
    }

    @Test
    public void whatIsNoLongerOnlineIsNotKept() {
        assertEquals(Z + "=" + W, PreReleaseCodes.toSave(map(A, B), map(Z, W)));
        assertEquals("all withdrawn", "", PreReleaseCodes.toSave(map(A, B), map()));
        assertEquals(map(A, B), restarted(map(A, B), map()));
    }

    @Test
    public void aCorrectionOfTheBuiltInTableIsSaved() {
        assertEquals(map(A, Y), restarted(map(A, B), map(A, Y)));
        assertEquals("until it is withdrawn", map(A, B), restarted(map(A, B), map()));
    }

    @Test
    public void savedJunkIsNothing() {
        for (String junk : new String[]{null, "", ",", "=", "x=1", "1=x", "1=2=3", "1"}) {
            assertEquals(junk, map(A, B), PreReleaseCodes.withSaved(map(A, B), junk));
        }
    }
}
