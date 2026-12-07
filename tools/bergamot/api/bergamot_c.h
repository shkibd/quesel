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
 * array of n malloc'ed strings.  Release it with bt_free_strings(). */
int bt_translate(void *handle, const char **texts, int n, char ***out);

void bt_free_strings(char **out, int n);
void bt_destroy(void *handle);
const char *bt_version(void);

#ifdef __cplusplus
}
#endif

#endif
