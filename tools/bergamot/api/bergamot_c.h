#ifndef BERGAMOT_ANDROID_C_API_H
#define BERGAMOT_ANDROID_C_API_H

#ifdef __cplusplus
extern "C" {
#endif

/* Create a translator from a model directory (containing config.yml) or a
 * config YAML path.  threads == 0 means 1 worker.  On failure returns NULL and,
 * if error != NULL, sets *error to a malloc'ed string (free() it). */
void *bt_create(const char *model_dir_or_config_yaml, int threads, char **error);

/* Translate n UTF-8 strings.  On success returns 0 and sets *out to a calloc'ed
 * array of n malloc'ed strings.  Release it with bt_free_strings().
 *
 * bt_translate_ex is the same, but on failure also sets *error (when error != NULL) to a
 * malloc'ed description from the translation engine, or leaves it NULL when the engine gave
 * none.  free() it.  bt_translate is the wrapper with no error out-parameter. */
int bt_translate_ex(void *handle, const char **texts, int n, char ***out, char **error);
int bt_translate(void *handle, const char **texts, int n, char ***out);

/* The same, but hands out each text as soon as it is translated, in any order, on the calling
 * thread: [each] gets [user], the index and the text, which is only valid during the call.  It
 * must not throw; anything but 0 stops the delivery.  Returns 0, 1 when it was stopped, or a
 * negative code with *error as above.  All texts are finished when it returns. */
typedef int (*bt_each)(void *user, int index, const char *text);
int bt_translate_each(void *handle, const char **texts, int n, bt_each each, void *user, char **error);

void bt_free_strings(char **out, int n);
void bt_destroy(void *handle);
const char *bt_version(void);

#ifdef __cplusplus
}
#endif

#endif
