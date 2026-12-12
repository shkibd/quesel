// Host test of quesel_jni_strings.h: toJava (UTF-8 to UTF-16) and toUtf8 (UTF-16 to UTF-8),
// with a fake JNIEnv, including the short stack path and the long heap path. Run:
//   J=$(dirname $(dirname $(readlink -f $(which javac))))
//   g++ -std=c++17 -I$J/include -I$J/include/linux -Itools/jni tools/jni/strings_test.cpp -o /tmp/strings_test && /tmp/strings_test
#include <jni.h>
#include <cstdio>
#include <cstring>
#include <string>
#include "quesel_jni_strings.h"

static std::u16string got;

static jstring JNICALL fakeNewString(JNIEnv*, const jchar* s, jsize n) {
    got.assign(reinterpret_cast<const char16_t*>(s), n);
    return reinterpret_cast<jstring>(1);
}

// A jstring in this test points at a std::u16string; the two calls the converter makes read it.
static jsize JNICALL fakeGetStringLength(JNIEnv*, jstring s) {
    return static_cast<jsize>(reinterpret_cast<const std::u16string*>(s)->size());
}

static void JNICALL fakeGetStringRegion(JNIEnv*, jstring s, jsize start, jsize len, jchar* buf) {
    const auto* text = reinterpret_cast<const std::u16string*>(s);
    std::memcpy(buf, text->data() + start, static_cast<size_t>(len) * sizeof(jchar));
}

static jstring asJstring(const std::u16string& text) {
    return reinterpret_cast<jstring>(const_cast<std::u16string*>(&text));
}

static int testToJava(JNIEnv* env) {
    int bad = 0;
    struct Case {
        const char* in;
        size_t n;
        std::u16string want;
        const char* name;
    };
    const std::string longAscii(1000, 'x');
    const std::string longEmoji = [] {
        std::string s;
        for (int i = 0; i < 200; ++i) s += "\xF0\x9F\x98\x80";  // U+1F600, 4 bytes -> 2 units
        return s;
    }();
    const std::u16string wantEmoji = [] {
        std::u16string s;
        for (int i = 0; i < 200; ++i) s += u"\U0001F600";
        return s;
    }();
    const Case cases[] = {
        {"", 0, u"", "empty"},
        {"a\0b", 3, std::u16string(u"a\0b", 3), "embedded NUL"},
        {"\xC0\xAF", 2, u"��", "overlong '/'"},
        {"\xE0\x80\xAF", 3, u"���", "overlong 3-byte"},
        {"\xF0\x80\x80\xAF", 4, u"����", "overlong 4-byte"},
        {"\xC2\x80", 2, u"\u0080", "smallest valid 2-byte"},
        {"\xE0\xA0\x80", 3, u"ࠀ", "smallest valid 3-byte"},
        {"\xF0\x90\x80\x80", 4, u"\U00010000", "smallest valid 4-byte"},
        {"a/\xC3\xA9", 4, u"a/é", "ASCII and 2-byte"},
        {"\xF0\x9F\x98\x80", 4, u"\U0001F600", "4-byte emoji"},
        {"\xED\xA0\x80", 3, u"���", "surrogate"},
        {longAscii.data(), longAscii.size(), std::u16string(1000, u'x'), "long ASCII"},
        {longEmoji.data(), longEmoji.size(), wantEmoji, "long 4-byte"},
    };
    for (const auto& c : cases) {
        got.clear();
        quesel_jni::toJava(env, c.in, c.n);
        if (got != c.want) {
            ++bad;
            std::printf("FAIL toJava %s: got %zu units, want %zu\n", c.name, got.size(), c.want.size());
        }
    }
    return bad;
}

static int testToUtf8(JNIEnv* env) {
    int bad = 0;
    struct Case {
        std::u16string in;
        bool null;
        std::string want;
        const char* name;
    };
    const std::u16string longAscii(1000, u'x');
    const std::u16string longEmoji = [] {
        std::u16string s;
        for (int i = 0; i < 200; ++i) s += u"\U0001F600";
        return s;
    }();
    std::string wantLongEmoji;
    for (int i = 0; i < 200; ++i) wantLongEmoji += "\xF0\x9F\x98\x80";
    // A lone surrogate has no universal character name; append it as a code unit.
    std::u16string unpairedHigh = u"a";
    unpairedHigh.push_back(static_cast<char16_t>(0xd800));
    unpairedHigh += u"b";
    std::u16string unpairedLow = u"a";
    unpairedLow.push_back(static_cast<char16_t>(0xdc00));
    unpairedLow += u"b";
    const Case cases[] = {
        {u"", true, "", "null"},
        {u"", false, "", "empty"},
        {u"a/\u00e9", false, "a/\xC3\xA9", "ASCII and 2-byte"},
        {std::u16string(u"a\0b", 3), false, std::string("a\0b", 3), "embedded NUL"},
        {u"\U0001F600", false, "\xF0\x9F\x98\x80", "4-byte emoji"},
        {unpairedHigh, false, "a\xEF\xBF\xBD" "b", "unpaired high surrogate"},
        {unpairedLow, false, "a\xEF\xBF\xBD" "b", "unpaired low surrogate"},
        {longAscii, false, std::string(1000, 'x'), "long ASCII"},
        {longEmoji, false, wantLongEmoji, "long 4-byte"},
    };
    for (const auto& c : cases) {
        const std::string out = quesel_jni::toUtf8(env, c.null ? nullptr : asJstring(c.in));
        if (out != c.want) {
            ++bad;
            std::printf("FAIL toUtf8 %s: got %zu bytes, want %zu\n", c.name, out.size(), c.want.size());
        }
    }
    return bad;
}

int main() {
    JNINativeInterface_ table;
    std::memset(&table, 0, sizeof table);
    table.NewString = fakeNewString;
    table.GetStringLength = fakeGetStringLength;
    table.GetStringRegion = fakeGetStringRegion;
    JNIEnv_ envObj;
    envObj.functions = &table;
    JNIEnv* env = &envObj;
    const int bad = testToJava(env) + testToUtf8(env);
    std::printf(bad ? "%d failures\n" : "all ok\n", bad);
    return bad;
}
