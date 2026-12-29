// Small C ABI around bergamot-translator. The Android app reaches it through bergamot_jni.cpp;
// bt_cli.cpp uses the same ABI on a desktop.
//
//   void* bt_create(const char* model_dir_or_config_yaml, int threads, char** error);
//   int   bt_translate(void* h, const char** texts, int n, char*** out);
//   int   bt_translate_each(void* h, const char** texts, int n, bt_each each, void* user, char** error);
//   void  bt_free_strings(char** out, int n);
//   void  bt_destroy(void* h);
//
// HTML, alignment and quality estimation are disabled; decoding is whatever the
// model config says (the Mozilla configs use greedy beam-size 1 + shortlist).

#include <cstdlib>
#include <memory>
#include <stdexcept>
#include <string>

#include "bergamot_c_internal.h"
#include "bt_handle.h"
#include "translator/parser.h"
#include "translator/service.h"
#include "translator/translation_model.h"
#include "shared_service.h"

using bt_internal::isDirectory;
using bt_internal::isRegularFile;
using bt_internal::setError;

extern "C" {

BT_EXPORT const char *bt_version();

BT_EXPORT void *bt_create(const char *model_dir_or_config_yaml, int threads, char **error);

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
