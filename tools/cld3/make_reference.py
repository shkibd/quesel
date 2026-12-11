#!/usr/bin/env python3
"""Generate core/src/test/resources/langid/cld3-reference.jsonl with gcld3.

The texts are our own sentences (tools/cld3/corpus.txt) plus mechanical variants:
upper case, UI-like suffixes, digits, URLs, emoji, single words and mixed scripts.
Each line stores the binding's FindLanguage result and its top three
FindTopNMostFreqLangs results, using the same min/max bytes as the Kotlin port.

Run with a Python environment that has gcld3 3.0.13 installed:

    timeout 120 /path/to/venv/bin/python tools/cld3/make_reference.py \
        --out core/src/test/resources/langid/cld3-reference.jsonl
"""

import argparse
import json
import os
import sys

EDGE_TEXTS = [
    "abc", "OK", "Wi-Fi", "https://example.com", "12345", "🙂🙂🙂",
    "Hello Привет", "東京 Tokyo", "مرحبا hello", "Привет, world!",
    "Dzień dobry, hello", "Guten Tag, bonjour", "Café 2026", "naïve façade",
    "ALL CAPS TEXT", "mixed CASE 123", "email@example.com", "3.14 + 2.71",
    "Hello, world!", "日本語 and English", "한국어 텍스트", "中文测试",
    "Ελληνικά and English", "עברית ו English", "العربية و English",
    "हिन्दी और English", "Русский и English", "Türkçe metin",
    "Português do Brasil", "Español de México", "Français québécois",
    "Deutsch mit Umlauten: äöüß", "Polskie znaki: ąćęłńóśźż",
    "Čeština: příliš žluťoučký kůň", "Slovenčina: ľščťžýáíé",
    "Magyar: árvíztűrő tükörfúrógép", "Română: șțăîâ", "Български: ъъъ",
    "Українська: їєґ", "Srpski: љњџ", "Hrvatski: čćđšž",
    "Bahasa Indonesia: cuaca cerah", "Bahasa Melayu: cuaca cerah",
    "Filipino: magandang umaga", "Kiswahili: habari ya asubuhi",
    "Esperanto: saluton mondo", "Cebuano: maayong buntag",
    "Hawaiian: aloha kakahiaka", "Welsh: bore da", "Irish: dia duit",
    "Scottish Gaelic: madainn mhath", "Basque: egun on", "Catalan: bon dia",
    "Galician: bos días", "Maltese: il-ġurnata t-tajba",
    "Luxembourgish: gudden Dag", "Afrikaans: goeie môre", "Xhosa: molo",
    "Yoruba: ẹ káàrọ̀", "Igbo: ụtụtụ ọma", "Somali: subax wanaagsan",
    "Amharic: እንደምን አደሩ", "Georgian: დილა მშვიდობისა",
    "Armenian: բարի լույս", "Azerbaijani: sabahınız xeyir",
    "Kazakh: қайырлы таң", "Mongolian: өглөөний мэнд",
    "Nepali: शुभ प्रभात", "Sinhala: සුබ උදෑසනක්", "Khmer: អរុណសួស្តី",
    "Lao: ສະບາຍດີຕອນເຊົ້າ", "Burmese: မင်္ဂလာပါ",
    "Tamil: காலை வணக்கம்", "Telugu: శుభోదయం", "Kannada: ಶುಭೋದಯ",
    "Malayalam: സുപ്രഭാതം", "Gujarati: સુપ્રભાત", "Punjabi: ਸਤ ਸ੍ਰੀ ਅਕਾਲ",
    "Marathi: सुप्रभात", "Bengali: শুভ সকাল", "Urdu: صبح بخیر",
    "Thai: อรุณสวัสดิ์", "Vietnamese: chào buổi sáng",
    "Japanese: おはようございます", "Korean: 좋은 아침입니다",
    "Chinese: 早上好", "Russian: доброе утро", "Arabic: صباح الخير",
]


def load_corpus(path):
    corpus = {}
    with open(path, encoding="utf-8") as source:
        for line in source:
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            code, text = line.split("\t", 1)
            corpus.setdefault(code, []).append(text)
    return corpus


def variants(sentences):
    out = list(sentences)
    for sentence in sentences:
        upper = sentence.upper()
        if upper != sentence:
            out.append(upper)
        out.append(sentence + " 2026!")
        out.append(sentence + " 🙂 https://example.com")
        out.append(sentence + " 123")
        words = sentence.split()
        if words:
            out.append(words[0])
        if len(sentence) >= 10:
            out.append(sentence[:10])
        for other in sentences:
            out.append(sentence + " " + other)
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True)
    parser.add_argument("--corpus", default=os.path.join(os.path.dirname(__file__), "corpus.txt"))
    args = parser.parse_args()

    try:
        import gcld3
    except ImportError:
        print("gcld3 is not installed; see tools/cld3/README.md", file=sys.stderr)
        return 2

    corpus = load_corpus(args.corpus)
    texts = []
    seen = set()

    def add(text, code=None):
        text = text[:500]
        if len(text) < 3 or text in seen:
            return
        seen.add(text)
        texts.append((text, code))

    for code, sentences in corpus.items():
        for text in variants(sentences):
            add(text, code)
        # Long texts exercise the 700-byte snippet selection (CJK crosses it at
        # about 233 characters).
        joined = " ".join(sentences)
        long_text = (joined + " ") * 20
        add(long_text[:250], code)
        add(long_text[:500], code)
    for text in EDGE_TEXTS:
        add(text)
    if len(texts) < 600:
        for code, sentences in corpus.items():
            for first in sentences:
                for second in sentences:
                    add((first + " " + second + " " + first)[:500], code)
    if len(texts) < 600:
        raise SystemExit("only %d texts; add more corpus lines" % len(texts))

    identifier = gcld3.NNetLanguageIdentifier(0, 700)
    with open(args.out, "w", encoding="utf-8") as out:
        for text, code in texts:
            single = identifier.FindLanguage(text=text)
            top = identifier.FindTopNMostFreqLangs(text=text, num_langs=3)
            row = {
                "text": text,
                "language": code,
                "single": {
                    "language": single.language,
                    "probability": single.probability,
                    "reliable": single.is_reliable,
                },
                "top": [
                    {
                        "language": item.language,
                        "probability": item.probability,
                        "reliable": item.is_reliable,
                    }
                    for item in top
                ],
            }
            out.write(json.dumps(row, ensure_ascii=False) + "\n")
    print("wrote %d texts (min %d, max %d characters), %d languages in the corpus" %
          (len(texts), min(len(text) for text, _ in texts), max(len(text) for text, _ in texts), len(corpus)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
