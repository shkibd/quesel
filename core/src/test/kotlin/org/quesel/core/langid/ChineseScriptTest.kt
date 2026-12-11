package org.quesel.core.langid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChineseScriptTest {
    @Test
    fun newsSentences() {
        assertTrue(ChineseScript.isTraditional("臺灣的新聞報導說，這項政策將會影響許多人的生活。"))
        assertFalse(ChineseScript.isTraditional("台湾的新闻报道说，这项政策将会影响许多人的生活。"))
    }

    @Test
    fun uiStrings() {
        assertTrue(ChineseScript.isTraditional("設定 網路 電池 螢幕 通知"))
        assertFalse(ChineseScript.isTraditional("设置 网络 电池 屏幕 通知"))
        assertTrue(ChineseScript.isTraditional("繁體中文"))
        assertFalse(ChineseScript.isTraditional("简体中文"))
    }

    @Test
    fun shortLabels() {
        assertTrue(ChineseScript.isTraditional("開啟"))
        assertFalse(ChineseScript.isTraditional("关闭"))
        assertTrue(ChineseScript.isTraditional("電腦"))
        assertFalse(ChineseScript.isTraditional("电脑"))
        assertTrue(ChineseScript.isTraditional("手機"))
        assertFalse(ChineseScript.isTraditional("手机"))
    }

    @Test
    fun latinAndDigitsAreIgnored() {
        assertTrue(ChineseScript.isTraditional("Wi-Fi 設定 2026 網路 5G"))
        assertFalse(ChineseScript.isTraditional("Wi-Fi 设置 2026 网络 5G"))
        assertFalse(ChineseScript.isTraditional("A國国B"))
    }

    @Test
    fun japaneseKanjiDoesNotForceTraditional() {
        // Only called after CLD3 said zh, but the function itself must stay neutral here.
        assertFalse(ChineseScript.isTraditional("今日は良い天気ですね。学校へ行きます。"))
    }

    @Test
    fun tiesStaySimplified() {
        assertFalse(ChineseScript.isTraditional("國国"))
        assertFalse(ChineseScript.isTraditional("們们"))
        assertFalse(ChineseScript.isTraditional("國家国家"))
    }

    @Test
    fun singleCharactersAndEmpty() {
        assertTrue(ChineseScript.isTraditional("國"))
        assertFalse(ChineseScript.isTraditional("国"))
        assertFalse(ChineseScript.isTraditional(""))
    }
}
