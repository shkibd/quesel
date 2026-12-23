package org.quesel.core.ocr

/**
 * The one lock for loading the libraries that use ncnn's OpenMP: libquesel_ncnn.so (which opens
 * libncnn.so) and libquesel_ocr.so. Loaded at the same moment by two threads, one held the
 * loader's lock and wanted OpenMP's, the other the reverse. The process then never loaded a
 * library again, and no screenshot reached it ("Screenshot failed (-1)" until a restart).
 */
internal object NativeLoad
