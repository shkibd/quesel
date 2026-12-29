// What a handle of the C ABI points to (bergamot_c.cpp opens and closes it, bergamot_translate.cpp uses it).
#pragma once

#include <memory>

#include "translator/service.h"
#include "translator/translation_model.h"

#if defined(_WIN32)
#define BT_EXPORT __declspec(dllexport)
#else
#define BT_EXPORT __attribute__((visibility("default")))
#endif

struct BtHandle {
  std::shared_ptr<marian::bergamot::AsyncService> service;
  std::shared_ptr<marian::bergamot::TranslationModel> model;
};
