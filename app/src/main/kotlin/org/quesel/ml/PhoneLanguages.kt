package org.quesel.ml

import android.os.LocaleList
import org.quesel.core.mt.MtLanguages

/** The languages the phone is set to, as the catalogue names them, in the user's order. */
fun phoneLanguages(): List<String> = LocaleList.getDefault().let { l -> (0 until l.size()).map { l[it] } }
    .map { MtLanguages.code(it.language, it.script, it.country) }.distinct()
