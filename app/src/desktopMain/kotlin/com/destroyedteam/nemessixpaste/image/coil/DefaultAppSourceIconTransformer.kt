package com.destroyedteam.nemessixpaste.image.coil

import coil3.transform.Transformation

object DefaultAppSourceIconTransformer : AppSourceIconTransformer {

    override val transformations: List<Transformation> = listOf(AppSourceIconTrimTransformation)

    override fun requestSize(sizePx: Int): Int = AppSourceIconTrimTransformation.requestSize(sizePx)
}
