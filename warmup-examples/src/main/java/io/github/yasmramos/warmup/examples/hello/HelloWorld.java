package io.github.yasmramos.warmup.examples.hello;

import io.github.yasmramos.warmup.core.Warmup;

/**
 * Smallest useful Warmup application: start the container, resolve a bean,
 * print something.
 *
 * <p>Run it on the JVM with {@code java -cp ... HelloWorld}, or build a native
 * image with {@code mvn -Pnative -pl warmup-examples package} and run
 * {@code target/hello-world}.</p>
 */
public final class HelloWorld {

    private HelloWorld() {
    }

    /**
     * Entry point.
     *
     * @param args optional name to greet
     */
    public static void main(String[] args) {
        try (Warmup warmup = Warmup.builder().registerShutdownHook(false).build()) {
            System.out.println(warmup.resolve(GreetingService.class).greet(args.length > 0 ? args[0] : null));
        }
    }
}
