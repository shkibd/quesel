// Host test of quesel_jni_strings.h toJava (UTF-8 to UTF-16) with a fake JNIEnv. Run:
//   J=$(dirname $(dirname $(readlink -f $(which javac))))
//   g++ -std=c++17 -I$J/include -I$J/include/linux -Itools/jni tools/jni/strings_test.cpp -o /tmp/strings_test && /tmp/strings_test
#include <jni.h>
#include <cstdio>
#include <cstring>
#include <string>
#include "quesel_jni_strings.h"
static std::u16string got;
static jstring JNICALL fakeNewString(JNIEnv*, const jchar* s, jsize n) { got.assign((const char16_t*)s, n); return (jstring)1; }
int main() {
    JNINativeInterface_ table; std::memset(&table, 0, sizeof table);
    table.NewString = fakeNewString;
    JNIEnv_ envObj; envObj.functions = &table; JNIEnv* env = &envObj;
    struct C { const char* in; size_t n; std::u16string want; } cases[] = {
        {"\xC0\xAF", 2, u"��"},          // overlong '/'
        {"\xE0\x80\xAF", 3, u"���"},
        {"\xF0\x80\x80\xAF", 4, u"����"},
        {"\xC2\x80", 2, u"\u0080"},                 // smallest valid 2-byte
        {"\xE0\xA0\x80", 3, u"ࠀ"},
        {"\xF0\x90\x80\x80", 4, u"\U00010000"},
        {"a/\xC3\xA9", 4, u"a/é"},
        {"\xED\xA0\x80", 3, u"���"}, // surrogate
    };
    int bad = 0;
    for (auto& c : cases) { got.clear(); quesel_jni::toJava(env, c.in, c.n); if (got != c.want) { bad++; std::printf("FAIL case len %zu got %zu units\n", c.n, got.size()); } }
    std::printf(bad ? "%d failures\n" : "all ok\n", bad); return bad;
}
