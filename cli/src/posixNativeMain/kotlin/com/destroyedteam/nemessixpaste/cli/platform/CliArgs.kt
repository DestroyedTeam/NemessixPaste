package com.destroyedteam.nemessixpaste.cli.platform

/** Console code page configuration is a no-op on POSIX platforms (UTF-8 by locale). */
internal fun configurePlatformConsole() = Unit

/** POSIX process arguments are already byte-transparent UTF-8 strings. */
internal fun resolvePlatformArgs(fallbackArgs: Array<String>): Array<String> = fallbackArgs
