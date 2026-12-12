// Small C ABI around bergamot-translator. The Android app reaches it through bergamot_jni.cpp;
// bt_cli.cpp uses the same ABI on a desktop.
//
//   void* bt_create(const char* model_dir_or_config_yaml, int threads, char** error);
//   int   bt_translate(void* h, const char** texts, int n, char*** out);
//   void  bt_free_strings(char** out, int n);
//   void  bt_destroy(void* h);
//
// HTML, alignment and quality estimation are disabled; decoding is whatever the
// model config says (the Mozilla configs use greedy beam-size 1 + shortlist).

#include <cstdlib>
#include <condition_variable>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

#include "bergamot_c_internal.h"
#include "translator/parser.h"
#include "translator/response.h"
#include "translator/response_options.h"
#include "translator/service.h"
#include "translator/translation_model.h"
#include "shared_service.h"

using bt_internal::dupString;
using bt_internal::isDirectory;
using bt_internal::isRegularFile;
using bt_internal::setError;

#if defined(_WIN32)
#define BT_EXPORT __declspec(dllexport)
#else
#define BT_EXPORT __attribute__((visibility("default")))
#endif

namespace {

using marian::bergamot::AsyncService;
using marian::bergamot::Response;
using marian::bergamot::ResponseOptions;
using marian::bergamot::TranslationModel;

struct BtHandle {
  std::shared_ptr<AsyncService> service;
  std::shared_ptr<TranslationModel> model;
};

}  // namespace

extern "C" {

BT_EXPORT const char *bt_version();

BT_EXPORT void *bt_create(const char *model_dir_or_config_yaml, int threads, char **error);

BT_EXPORT int bt_translate(void *handle, const char **texts, int n, char ***out);

BT_EXPORT int bt_translate_ex(void *handle, const char **texts, int n, char ***out, char **error);

BT_EXPORT void bt_free_strings(char **out, int n);

BT_EXPORT void bt_destroy(void *handle);

}  // extern "C"

extern "C" BT_EXPORT const char *bt_version() { return "bergamot-translator 0.1.94 + bt-capi 1"; }

extern "C" BT_EXPORT void *bt_create(const char *model_dir_or_config_yaml, int threads, char **error) {
  if (error != nullptr) {
    *error = nullptr;
  }
  try {
    if (model_dir_or_config_yaml == nullptr || model_dir_or_config_yaml[0] == '\0') {
      throw std::runtime_error("empty model path");
    }
    std::string path(model_dir_or_config_yaml);
    if (isDirectory(path)) {
      if (path.back() != '/') {
        path += '/';
      }
      path += "config.yml";
    }
    if (!isRegularFile(path)) {
      throw std::runtime_error("config file not found: " + path);
    }

    auto options = marian::bergamot::parseOptionsFromFilePath(path);

    auto handle = std::make_unique<BtHandle>();
    handle->service = acquireService(threads > 0 ? static_cast<size_t>(threads) : 1);
    try {
      handle->model = handle->service->createCompatibleModel(options);
    } catch (...) {
      releaseService(handle->service);
      throw;
    }
    return handle.release();
  } catch (const std::exception &e) {
    setError(error, std::string("bt_create: ") + e.what());
    return nullptr;
  } catch (...) {
    setError(error, "bt_create: unknown error");
    return nullptr;
  }
}

extern "C" BT_EXPORT int bt_translate_ex(void *voidHandle, const char **texts, int n, char ***out,
                                          char **error) {
  if (out != nullptr) {
    *out = nullptr;
  }
  if (error != nullptr) {
    *error = nullptr;
  }
  if (voidHandle == nullptr || (n > 0 && texts == nullptr) || n < 0 || out == nullptr) {
    setError(error, "invalid arguments");
    return -1;
  }
  if (n == 0) {
    return 0;
  }
  auto *handle = static_cast<BtHandle *>(voidHandle);

  char **result = static_cast<char **>(std::calloc(static_cast<size_t>(n), sizeof(char *)));
  if (result == nullptr) {
    setError(error, "out of memory");
    return -1;
  }

  struct State {
    std::mutex mutex;
    std::condition_variable done;
    int remaining{0};
    bool failed{false};
    std::string error;
    std::vector<std::string> outputs;
  } state;
  state.outputs.resize(static_cast<size_t>(n));

  ResponseOptions options;
  options.HTML = false;
  options.alignment = false;
  options.qualityScores = false;
  options.sentenceMappings = false;
  options.concatStrategy = marian::bergamot::ConcatStrategy::FAITHFUL;

  // remaining is incremented *before* enqueueing so a fast callback can never
  // decrement it first.  If enqueueing throws, the increment is undone and we
  // still wait for every already-enqueued callback before returning; callbacks
  // capture this stack state by reference.
  for (int i = 0; i < n; ++i) {
    {
      std::lock_guard<std::mutex> lock(state.mutex);
      ++state.remaining;
    }
    try {
      std::string source = texts[i] != nullptr ? texts[i] : "";
      handle->service->translate(
          handle->model, std::move(source),
          [&state, i](Response &&response) {
            // The guard runs even if reading or storing the response throws, so the waiting
            // bt_translate always wakes; a failed callback is recorded instead of deadlocking.
            struct Finish {
              State &state;
              ~Finish() {
                std::lock_guard<std::mutex> lock(state.mutex);
                if (--state.remaining == 0) state.done.notify_one();
              }
            } finish{state};
            try {
              std::string translated = response.target.text;
              std::lock_guard<std::mutex> lock(state.mutex);
              state.outputs[static_cast<size_t>(i)] = std::move(translated);
            } catch (const std::exception &e) {
              std::lock_guard<std::mutex> lock(state.mutex);
              state.failed = true;
              try { state.error = e.what(); } catch (...) {}
            } catch (...) {
              std::lock_guard<std::mutex> lock(state.mutex);
              state.failed = true;
            }
          },
          options);
    } catch (const std::exception &e) {
      {
        std::lock_guard<std::mutex> lock(state.mutex);
        --state.remaining;
        state.failed = true;
        state.error = e.what();
      }
      break;
    } catch (...) {
      {
        std::lock_guard<std::mutex> lock(state.mutex);
        --state.remaining;
        state.failed = true;
        state.error = "unknown error";
      }
      break;
    }
  }

  std::unique_lock<std::mutex> lock(state.mutex);
  state.done.wait(lock, [&state] { return state.remaining == 0; });

  if (state.failed) {
    std::free(result);
    // The engine's own text is the useful part of a failed translation; the caller decides
    // how much of it to show. An empty message (a failure that threw no std::exception) still
    // gets a generic one so the Java side never sees a null reason.
    setError(error, state.error.empty() ? "translation failed" : state.error);
    return -2;
  }

  for (int i = 0; i < n; ++i) {
    result[i] = dupString(state.outputs[static_cast<size_t>(i)]);
    if (result[i] == nullptr) {
      bt_free_strings(result, i);
      setError(error, "out of memory");
      return -3;
    }
  }
  *out = result;
  return 0;
}

extern "C" BT_EXPORT int bt_translate(void *handle, const char **texts, int n, char ***out) {
  return bt_translate_ex(handle, texts, n, out, nullptr);
}

extern "C" BT_EXPORT void bt_free_strings(char **out, int n) {
  if (out == nullptr) {
    return;
  }
  for (int i = 0; i < n; ++i) {
    std::free(out[i]);
  }
  std::free(out);
}

extern "C" BT_EXPORT void bt_destroy(void *voidHandle) {
  if (voidHandle == nullptr) {
    return;
  }
  auto *handle = static_cast<BtHandle *>(voidHandle);
  // The caller has no translation running on this model, so nothing queued refers to it.
  handle->model.reset();
  releaseService(handle->service);
  delete handle;
}
