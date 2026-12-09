package org.quesel.core.ocr

import com.sun.jna.Library
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference

/**
 * The subset of ncnn's C API the app calls, through JNA. Kept apart from [NcnnNet] so the
 * native surface is one short file.
 */
@Suppress("FunctionName")
interface NcnnLib : Library {
    fun ncnn_option_create(): Pointer
    fun ncnn_option_destroy(opt: Pointer)
    fun ncnn_option_set_num_threads(opt: Pointer, n: Int)
    fun ncnn_option_set_use_fp16_arithmetic(opt: Pointer, enable: Int)
    fun ncnn_option_set_use_local_pool_allocator(opt: Pointer, enable: Int)
    fun ncnn_option_set_use_fp16_storage(opt: Pointer, enable: Int)
    fun ncnn_option_set_use_fp16_packed(opt: Pointer, enable: Int)
    fun ncnn_option_set_blob_allocator(opt: Pointer, allocator: Pointer)
    fun ncnn_option_set_workspace_allocator(opt: Pointer, allocator: Pointer)
    fun ncnn_allocator_create_pool_allocator(): Pointer
    fun ncnn_allocator_create_unlocked_pool_allocator(): Pointer
    fun ncnn_allocator_destroy(allocator: Pointer)
    fun ncnn_net_create(): Pointer
    fun ncnn_net_destroy(net: Pointer)
    fun ncnn_net_set_option(net: Pointer, opt: Pointer)
    fun ncnn_net_load_param(net: Pointer, path: String): Int
    fun ncnn_net_load_model(net: Pointer, path: String): Int
    fun ncnn_net_get_input_name(net: Pointer, i: Int): String
    fun ncnn_net_get_output_name(net: Pointer, i: Int): String
    fun ncnn_net_get_output_count(net: Pointer): Int
    fun ncnn_extractor_create(net: Pointer): Pointer
    fun ncnn_extractor_destroy(ex: Pointer)
    fun ncnn_extractor_input(ex: Pointer, name: String, mat: Pointer): Int
    fun ncnn_extractor_extract(ex: Pointer, name: String, mat: PointerByReference): Int
    fun ncnn_mat_create_3d(w: Int, h: Int, c: Int, allocator: Pointer?): Pointer
    fun ncnn_mat_destroy(mat: Pointer)
    fun ncnn_mat_get_dims(mat: Pointer): Int
    fun ncnn_mat_get_w(mat: Pointer): Int
    fun ncnn_mat_get_h(mat: Pointer): Int
    fun ncnn_mat_get_c(mat: Pointer): Int
    fun ncnn_mat_get_cstep(mat: Pointer): NativeLong
    fun ncnn_mat_get_data(mat: Pointer): Pointer
}
