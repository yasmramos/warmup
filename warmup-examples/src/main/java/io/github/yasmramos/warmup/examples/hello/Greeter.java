package io.github.yasmramos.warmup.examples.hello;

import io.github.yasmramos.warmup.annotations.Singleton;

/**
 * A bean with no dependencies of its own.
 *
 * <p>Because the class carries {@link Singleton} the annotation processor
 * generates its factory at build time, which is what lets the native image
 * create it without reflection.</p>
 */
@Singleton
public class Greeter {

    /**
     * Greets somebody.
     *
     * @param name the name to greet, or {@code null} for the default
     * @return the greeting
     */
    public String greet(String name) {
        String target = (name == null || name.isBlank()) ? "Warmup" : name.trim();
        return "Hello, " + target + "!";
    }
}
