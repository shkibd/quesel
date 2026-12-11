package org.quesel.capture

/** Picture pixels to overlay-view pixels: scale, then shift by the picture's place on screen. */
internal class Mapping(val dx: Float, val dy: Float, val sx: Float, val sy: Float)
