package io.github.yasmramos.warmup.core.jit;

import io.github.yasmramos.warmup.core.annotation.Internal;
/**
 * Exception thrown when JIT compilation fails.
 */
@Internal
public class CompilationException extends Exception {

    public CompilationException(String message) {
        super(message);
    }

    public CompilationException(String message, Throwable cause) {
        super(message, cause);
    }
}
