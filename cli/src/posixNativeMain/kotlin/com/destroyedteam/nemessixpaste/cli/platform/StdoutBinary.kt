package com.destroyedteam.nemessixpaste.cli.platform

/** No-op: POSIX stdout has no text/binary mode distinction. */
fun prepareStdoutForBinary() = Unit

fun prepareStdinForBinary() = Unit
