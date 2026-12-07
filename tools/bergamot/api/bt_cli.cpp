// Minimal CLI over the same C ABI used by the Android JNA binding.
// Reads one UTF-8 sentence per line, writes one translation per line and a
// machine-readable stats line to stderr.

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

#include "bergamot_c.h"

namespace {

long peakRssKb() {
  std::ifstream status("/proc/self/status");
  std::string line;
  while (std::getline(status, line)) {
    if (line.rfind("VmHWM:", 0) == 0) {
      return std::strtol(line.c_str() + 6, nullptr, 10);
    }
  }
  return -1;
}

std::string oneLine(std::string s) {
  for (char &c : s) {
    if (c == '\n' || c == '\r' || c == '\t') {
      c = ' ';
    }
  }
  // trim
  size_t begin = s.find_first_not_of(' ');
  if (begin == std::string::npos) {
    return "";
  }
  size_t end = s.find_last_not_of(' ');
  return s.substr(begin, end - begin + 1);
}

void usage() {
  std::fprintf(stderr,
               "usage: bt-cli --model DIR|config.yml [--threads N] [--input FILE]\n"
               "              [--repeat N] [--stats-json FILE] [TEXT ...]\n");
}

}  // namespace

int main(int argc, char **argv) {
  std::string model;
  std::string inputPath;
  int threads = 1;
  int repeat = 1;
  std::string statsPath;
  std::vector<std::string> inlineTexts;

  for (int i = 1; i < argc; ++i) {
    std::string arg = argv[i];
    auto need = [&](const char *what) -> const char * {
      if (i + 1 >= argc) {
        std::fprintf(stderr, "bt-cli: %s requires a value\n", what);
        std::exit(2);
      }
      return argv[++i];
    };
    if (arg == "--model" || arg == "-m") {
      model = need("--model");
    } else if (arg == "--threads" || arg == "-t") {
      threads = std::atoi(need("--threads"));
    } else if (arg == "--input" || arg == "-i") {
      inputPath = need("--input");
    } else if (arg == "--repeat") {
      repeat = std::atoi(need("--repeat"));
    } else if (arg == "--stats-json") {
      statsPath = need("--stats-json");
    } else if (arg == "--help" || arg == "-h") {
      usage();
      return 0;
    } else if (arg.rfind("--", 0) == 0) {
      std::fprintf(stderr, "bt-cli: unknown option %s\n", arg.c_str());
      usage();
      return 2;
    } else {
      inlineTexts.push_back(arg);
    }
  }
  if (model.empty()) {
    usage();
    return 2;
  }
  if (threads < 1) {
    threads = 1;
  }
  if (repeat < 1) {
    repeat = 1;
  }

  std::vector<std::string> texts;
  if (!inputPath.empty()) {
    std::ifstream in(inputPath);
    if (!in) {
      std::fprintf(stderr, "bt-cli: cannot read %s\n", inputPath.c_str());
      return 2;
    }
    std::string line;
    while (std::getline(in, line)) {
      if (!line.empty() && line.back() == '\r') {
        line.pop_back();
      }
      if (!line.empty()) {
        texts.push_back(line);
      }
    }
  } else {
    texts = inlineTexts;
  }
  if (texts.empty()) {
    std::fprintf(stderr, "bt-cli: no input text\n");
    return 2;
  }

  auto loadStart = std::chrono::steady_clock::now();
  char *error = nullptr;
  void *handle = bt_create(model.c_str(), threads, &error);
  auto loadEnd = std::chrono::steady_clock::now();
  if (handle == nullptr) {
    std::fprintf(stderr, "bt-cli: bt_create failed: %s\n", error != nullptr ? error : "(no message)");
    std::free(error);
    return 1;
  }

  std::vector<const char *> ptrs;
  ptrs.reserve(texts.size());
  for (const auto &t : texts) {
    ptrs.push_back(t.c_str());
  }

  std::vector<std::string> outputs;
  int rc = 0;
  auto translateStart = std::chrono::steady_clock::now();
  for (int r = 0; r < repeat && rc == 0; ++r) {
    char **out = nullptr;
    rc = bt_translate(handle, ptrs.data(), static_cast<int>(ptrs.size()), &out);
    if (rc == 0) {
      outputs.assign(out, out + ptrs.size());
      bt_free_strings(out, static_cast<int>(ptrs.size()));
    }
  }
  auto translateEnd = std::chrono::steady_clock::now();

  if (rc != 0) {
    std::fprintf(stderr, "bt-cli: bt_translate failed with code %d\n", rc);
    bt_destroy(handle);
    return 1;
  }

  for (const auto &o : outputs) {
    std::printf("%s\n", oneLine(o).c_str());
  }
  std::fflush(stdout);

  double loadMs = std::chrono::duration<double, std::milli>(loadEnd - loadStart).count();
  double translateMs = std::chrono::duration<double, std::milli>(translateEnd - translateStart).count();
  long rss = peakRssKb();
  if (!statsPath.empty()) {
    std::FILE *f = std::fopen(statsPath.c_str(), "w");
    if (f != nullptr) {
      std::fprintf(f,
                   "{\"sentences\":%zu,\"threads\":%d,\"repeat\":%d,\"load_ms\":%.3f,"
                   "\"translate_ms\":%.3f,\"ms_per_sentence\":%.3f,\"sentences_per_s\":%.3f,"
                   "\"rss_kb\":%ld}\n",
                   texts.size(), threads, repeat, loadMs, translateMs,
                   translateMs / static_cast<double>(texts.size() * repeat),
                   (static_cast<double>(texts.size() * repeat) * 1000.0) / translateMs, rss);
      std::fclose(f);
    }
  }
  std::fprintf(stderr,
               "{\"sentences\":%zu,\"threads\":%d,\"repeat\":%d,\"load_ms\":%.3f,"
               "\"translate_ms\":%.3f,\"ms_per_sentence\":%.3f,\"sentences_per_s\":%.3f,"
               "\"rss_kb\":%ld}\n",
               texts.size(), threads, repeat, loadMs, translateMs,
               translateMs / static_cast<double>(texts.size() * repeat),
               (static_cast<double>(texts.size() * repeat) * 1000.0) / translateMs, rss);

  bt_destroy(handle);
  return 0;
}
