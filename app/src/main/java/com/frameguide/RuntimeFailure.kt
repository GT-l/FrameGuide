package com.frameguide

/** Native runtime errors are recoverable here. Do not intercept cancellation or fatal VM errors. */
internal fun Throwable.checkRecoverable() {
    if (this is java.util.concurrent.CancellationException ||
        (this !is Exception && this !is OutOfMemoryError && this !is LinkageError)) throw this
}
