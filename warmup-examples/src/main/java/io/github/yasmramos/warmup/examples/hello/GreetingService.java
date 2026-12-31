package io.github.yasmramos.warmup.examples.hello;

import io.github.yasmramos.warmup.annotations.Inject;
import io.github.yasmramos.warmup.annotations.Singleton;

/**
 * A bean that depends on another bean through its constructor.
 */
@Singleton
public class GreetingService {

    private final Greeter greeter;

    /**
     * Creates the service.
     *
     * @param greeter the bean to delegate to
     */
    @Inject
    public GreetingService(Greeter greeter) {
        this.greeter = greeter;
    }

    /**
     * Greets somebody and says where the greeting came from.
     *
     * @param name the name to greet, or {@code null} for the default
     * @return the greeting
     */
    public String greet(String name) {
        return greeter.greet(name) + " (injected by Warmup)";
    }
}
