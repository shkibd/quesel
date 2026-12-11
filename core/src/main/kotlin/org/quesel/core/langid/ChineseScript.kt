package org.quesel.core.langid

/**
 * Tells Traditional Chinese from Simplified Chinese for the text CLD3 already called `zh`.
 *
 * CLD3 has one Chinese model and answers `zh` for both scripts.  Counting characters that
 * exist in only one of the two forms is enough to choose the catalogue's pack: a Traditional
 * character is one whose Simplified counterpart is a different character, and vice versa;
 * characters shared by both scripts are deliberately absent from both sets (about 180 pairs).
 * A tie stays Simplified.
 */
object ChineseScript {
    private val traditional = (
        "們這個說來時會為國學對經長開關問見東車門電話語讀書寫聽買賣錢銀價貴費資產業實" +
            "現點數據網絡線機腦軟體應該還過進運動發傳統認識覺記憶歡樂愛親與從無萬億歲歷" +
            "間區縣鄉鎮場園樓層鐵飛灣島陸際邊內醫藥護養習練課題試驗結員團隊組織議選舉黨" +
            "領導總處辦務職稱號碼證單報紙筆錄視聞聲戲劇館圖畫藝術節慶賀禮幣紅綠藍黃馬鳥" +
            "魚龍鳳龜齒頭臉腳髮麼嗎誰樣種類別將軍戰爭勝敗輸贏賽奧賓飯廳廚衛廁"
        ).toSet()

    private val simplified = (
        "们这个说来时会为国学对经长开关问见东车门电话语读书写听买卖钱银价贵费资产业实" +
            "现点数据网络线机脑软体应该还过进运动发传统认识觉记忆欢乐爱亲与从无万亿岁历" +
            "间区县乡镇场园楼层铁飞湾岛陆际边内医药护养习练课题试验结员团队组织议选举党" +
            "领导总处办务职称号码证单报纸笔录视闻声戏剧馆图画艺术节庆贺礼币红绿蓝黄马鸟" +
            "鱼龙凤龟齿头脸脚发么吗谁样种类别将军战争胜败输赢赛奥宾饭厅厨卫厕"
        ).toSet()

    fun isTraditional(text: String): Boolean {
        var traditionalCount = 0
        var simplifiedCount = 0
        var position = 0
        while (position < text.length) {
            val codepoint = text.codePointAt(position)
            if (Character.charCount(codepoint) == 1) {
                val character = codepoint.toChar()
                if (character in traditional) traditionalCount++
                else if (character in simplified) simplifiedCount++
            }
            position += Character.charCount(codepoint)
        }
        return traditionalCount > simplifiedCount
    }
}
