// The translate calls of the C ABI (bergamot_c.h).

#include <condition_variable>
#include <cstdlib>
#include <mutex>
#include <string>
#include <vector>

#include "bergamot_c.h"
#include "bergamot_c_internal.h"
#include "bt_handle.h"
#include "translator/response.h"
#include "translator/response_options.h"

using bt_internal::dupString;
using bt_internal::setError;
using marian::bergamot::Response;
using marian::bergamot::ResponseOptions;

extern "C" BT_EXPORT int bt_translate_each(void *voidHandle, const char **texts, int n, bt_each each, void *user,
                                            char **error) {
  if (error != nullptr) {
    *error = nullptr;
  }
  if (voidHandle == nullptr || (n > 0 && texts == nullptr) || n < 0 || each == nullptr) {
    setError(error, "invalid arguments");
    return -1;
  }
  auto *handle = static_cast<BtHandle *>(voidHandle);

  struct State {
    std::mutex mutex;
    std::condition_variable done;
    int remaining{0};
    bool failed{false};
    std::string error;
    std::vector<std::string> outputs;
    std::vector<int> ready;  // finished texts that were not handed out yet
  } state;
  state.outputs.resize(static_cast<size_t>(n));
  state.ready.reserve(static_cast<size_t>(n));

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
            // caller always wakes; a failed callback is recorded instead of deadlocking.
            struct Finish {
              State &state;
              ~Finish() {
                std::lock_guard<std::mutex> lock(state.mutex);
                --state.remaining;
                state.done.notify_one();
              }
            } finish{state};
            try {
              std::string translated = response.target.text;
              std::lock_guard<std::mutex> lock(state.mutex);
              state.outputs[static_cast<size_t>(i)] = std::move(translated);
              state.ready.push_back(i);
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

  // [each] runs here, on the caller's thread and outside the lock: the workers go on meanwhile. When it
  // asks to stop, the texts under way are still waited for.
  bool wanted = true;
  std::vector<int> now;
  std::unique_lock<std::mutex> lock(state.mutex);
  while (true) {
    state.done.wait(lock, [&state] { return state.remaining == 0 || !state.ready.empty(); });
    now.swap(state.ready);
    const bool last = state.remaining == 0;
    lock.unlock();
    for (int i : now) {
      if (wanted && each(user, i, state.outputs[static_cast<size_t>(i)].c_str()) != 0) wanted = false;
    }
    now.clear();
    lock.lock();
    if (last) break;
  }

  if (state.failed) {
    // The engine's own text is the useful part of a failed translation; the caller decides
    // how much of it to show. An empty message (a failure that threw no std::exception) still
    // gets a generic one so the Java side never sees a null reason.
    setError(error, state.error.empty() ? "translation failed" : state.error);
    return -2;
  }
  return wanted ? 0 : 1;
}

namespace {
struct Collected {
  char **out;
  bool full;
};
int collect(void *user, int i, const char *text) {
  auto *c = static_cast<Collected *>(user);
  c->out[i] = dupString(text);
  if (c->out[i] == nullptr) c->full = true;
  return c->full ? 1 : 0;
}
}  // namespace

extern "C" BT_EXPORT int bt_translate_ex(void *handle, const char **texts, int n, char ***out, char **error) {
  if (error != nullptr) {
    *error = nullptr;
  }
  if (out == nullptr || n < 0) {
    setError(error, "invalid arguments");
    return -1;
  }
  *out = nullptr;
  if (n == 0) {
    return 0;
  }
  Collected all{static_cast<char **>(std::calloc(static_cast<size_t>(n), sizeof(char *))), false};
  if (all.out == nullptr) {
    setError(error, "out of memory");
    return -3;
  }
  const int code = bt_translate_each(handle, texts, n, collect, &all, error);
  if (code != 0) {
    bt_free_strings(all.out, n);
    if (all.full) setError(error, "out of memory");
    return all.full ? -3 : code;
  }
  *out = all.out;
  return 0;
}

extern "C" BT_EXPORT int bt_translate(void *handle, const char **texts, int n, char ***out) {
  return bt_translate_ex(handle, texts, n, out, nullptr);
}
