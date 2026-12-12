#ifndef BERGAMOT_C_INTERNAL_H
#define BERGAMOT_C_INTERNAL_H

// C++ helpers of the bergamot C ABI (bergamot_c.cpp); not part of the public C interface.
// Kept out of bergamot_c.cpp so that file stays inside its line budget.

#include <sys/stat.h>

#include <cstdlib>
#include <cstring>
#include <string>

namespace bt_internal {

/** A malloc'ed copy of [s] for a caller that frees it with free(); null on allocation failure. */
inline char *dupString(const std::string &s) {
  char *p = static_cast<char *>(std::malloc(s.size() + 1));
  if (p != nullptr) {
    std::memcpy(p, s.c_str(), s.size() + 1);
  }
  return p;
}

/** Sets *error to a malloc'ed copy of [message] when the caller asked for one. */
inline void setError(char **error, const std::string &message) {
  if (error != nullptr) {
    *error = dupString(message);
  }
}

inline bool isDirectory(const std::string &path) {
  struct stat st {};
  return ::stat(path.c_str(), &st) == 0 && S_ISDIR(st.st_mode);
}

inline bool isRegularFile(const std::string &path) {
  struct stat st {};
  return ::stat(path.c_str(), &st) == 0 && S_ISREG(st.st_mode);
}

}  // namespace bt_internal

#endif  // BERGAMOT_C_INTERNAL_H
