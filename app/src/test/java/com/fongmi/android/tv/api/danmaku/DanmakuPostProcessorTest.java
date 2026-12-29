package com.fongmi.android.tv.api.danmaku;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public class DanmakuPostProcessorTest {

    private static List<Comment> comments(Comment... items) {
        List<Comment> list = new ArrayList<>();
        for (Comment item : items) list.add(item);
        return list;
    }

    @Test
    public void convertsBetweenSimplifiedAndTraditionalOnlyWhenRequested() {
        List<Comment> simplified = DanmakuPostProcessor.convertText(comments(Comment.of(1, 1, null, "漢語測試")), 1);
        assertEquals("汉语测试", simplified.get(0).text);
        List<Comment> traditional = DanmakuPostProcessor.convertText(comments(Comment.of(1, 1, null, "汉语测试")), 2);
        assertEquals("漢語測試", traditional.get(0).text);
        List<Comment> untouched = DanmakuPostProcessor.convertText(comments(Comment.of(1, 1, null, "汉语测试")), 0);
        assertEquals("汉语测试", untouched.get(0).text);
    }

    @Test
    public void dropsBlacklistedComments() {
        List<Comment> result = DanmakuPostProcessor.applyBlacklist(
                comments(Comment.of(1, 1, null, "好看"), Comment.of(2, 1, null, "垃圾广告")),
                DanmakuPostProcessor.compileBlacklist(List.of("广告", "#注释", "[")));
        assertEquals(1, result.size());
        assertEquals("好看", result.get(0).text);
    }

    @Test
    public void mergeIsDisabledByNegativeTolerance() {
        List<Comment> result = DanmakuPostProcessor.mergeDuplicates(
                comments(Comment.of(1, 1, 0xFFFFFF, "same"), Comment.of(1, 1, 0xFFFFFF, "same")), -1, false);
        assertEquals(2, result.size());
    }

    @Test
    public void mergesIdenticalCommentsAndMarksTheCount() {
        List<Comment> result = DanmakuPostProcessor.mergeDuplicates(comments(
                Comment.of(1, 1, 0xFFFFFF, "same"),
                Comment.of(1, 1, 0xFFFFFF, "same"),
                Comment.of(1, 1, 0xFFFFFF, "same")), 0, false);
        assertEquals(1, result.size());
        assertEquals("samex3", result.get(0).text);
    }

    @Test
    public void keepsApartCommentsOutsideTheToleranceWindow() {
        List<Comment> result = DanmakuPostProcessor.mergeDuplicates(comments(
                Comment.of(1.0, 1, 0xFFFFFF, "same"),
                Comment.of(1.5, 1, 0xFFFFFF, "same")), 0, false);
        assertEquals(2, result.size());
    }

    @Test
    public void differentTimestampsInsideTheWindowGetACountSuffix() {
        List<Comment> result = DanmakuPostProcessor.mergeDuplicates(comments(
                Comment.of(1.0, 1, 0xFFFFFF, "same"),
                Comment.of(1.5, 1, 0xFFFFFF, "same")), 2000, false);
        assertEquals(1, result.size());
        assertEquals("samex2", result.get(0).text);
    }

    @Test
    public void distantColoursAreNeverMergedUnlessStyleIsIgnored() {
        List<Comment> input = comments(
                Comment.of(1, 1, 0xFF0000, "same"),
                Comment.of(1, 1, 0x00FF00, "same"));
        assertEquals(2, DanmakuPostProcessor.mergeDuplicates(input, 0, false).size());
        assertEquals(1, DanmakuPostProcessor.mergeDuplicates(input, 0, true).size());
    }

    @Test
    public void limitKeepsTheFirstCommentsOfACrowdedInstant() {
        List<Comment> result = DanmakuPostProcessor.limitPerScreen(comments(
                Comment.of(1.0, 1, null, "a"),
                Comment.of(1.0, 1, null, "b"),
                Comment.of(1.0, 1, null, "c")), 2, 8000, 5000);
        assertEquals(2, result.size());
        assertEquals("a", result.get(0).text);
        assertEquals("b", result.get(1).text);
    }

    @Test
    public void limitFreesTheWindowOnceCommentsExpired() {
        List<Comment> result = DanmakuPostProcessor.limitPerScreen(comments(
                Comment.of(1.0, 1, null, "a"),
                Comment.of(1.5, 1, null, "b"),
                Comment.of(30.0, 1, null, "c")), 2, 8000, 5000);
        assertEquals(3, result.size());
    }

    @Test
    public void fixedModesUseTheFixedDuration() {
        List<Comment> result = DanmakuPostProcessor.limitPerScreen(comments(
                Comment.of(1.0, Comment.MODE_TOP, null, "a"),
                Comment.of(7.0, Comment.MODE_TOP, null, "b")), 1, 8000, 5000);
        // 1.0 + 5s = 6.0 <= 7.0, so the top comment has already expired.
        assertEquals(2, result.size());
    }

    @Test
    public void smartColorOnlyFillsWhiteAndMissingColours() {
        List<Comment> result = DanmakuPostProcessor.applySmartColor(comments(
                Comment.of(1, 1, 0x123456, "authored"),
                Comment.of(2, 1, 0xFFFFFF, "plain"),
                Comment.of(3, 1, null, "missing")), true, 100);
        assertEquals(Integer.valueOf(0x123456), result.get(0).color);
        assertTrue(result.get(1).color != 0xFFFFFF);
        assertTrue(result.get(2).color != 0xFFFFFF);
    }

    @Test
    public void fullPipelineRunsInTheScriptOrder() {
        DanmakuPostProcessor.Options options = new DanmakuPostProcessor.Options();
        options.chConvert = 1;
        options.blacklist = DanmakuPostProcessor.compileBlacklist(List.of("广告"));
        options.mergeToleranceMs = 0;
        options.maxOnScreen = 10;
        options.smartColor = true;
        options.smartColorPercent = 100;
        List<Comment> result = DanmakuPostProcessor.process(comments(
                Comment.of(1, 1, 0xFFFFFF, "漢語"),
                Comment.of(1, 1, 0xFFFFFF, "漢語"),
                Comment.of(2, 1, null, "廣告")), options);
        assertEquals(1, result.size());
        // Two copies at the same timestamp stay unsuffixed; the script only appends xN when
        // more than two collapsed or their timestamps differed.
        assertEquals("汉语", result.get(0).text);
        assertTrue(result.get(0).color != 0xFFFFFF);
    }

    @Test
    public void blacklistReadsPatternsAndIgnoresBrokenOnes() {
        List<Pattern> patterns = DanmakuPostProcessor.compileBlacklist(List.of("ok", " ", "["));
        assertEquals(1, patterns.size());
    }
}
