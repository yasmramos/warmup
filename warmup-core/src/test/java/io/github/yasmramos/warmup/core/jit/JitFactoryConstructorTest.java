package io.github.yasmramos.warmup.core.jit;

import io.github.yasmramos.warmup.asm.AsmJITCompiler;
import io.github.yasmramos.warmup.core.container.Container;
import io.github.yasmramos.warmup.core.container.ContainerConfig;
import io.github.yasmramos.warmup.core.registry.BeanDefinition;
import io.github.yasmramos.warmup.core.scope.Scope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Regression: a definition registered without constructor metadata makes the JIT
 * compiler emit {@code new Bean()} even though the class only declares
 * {@code Bean(Dependency)}, which failed with {@code NoSuchMethodError} on the first
 * resolution instead of falling back to reflection.
 */
class JitFactoryConstructorTest {

    private Container container;

    @BeforeEach
    void setUp() {
        container = new Container(
                ContainerConfig.builder().autoDiscoverFactories(false).build(),
                new AsmJITCompiler());
    }

    @AfterEach
    void tearDown() {
        container.shutdown();
    }

    @Test
    void resolve_definitionWithoutConstructorMetadata_fallsBackToReflection() {
        container.registerDynamic(new BeanDefinition<>(Dependency.class, "dependency"));
        container.registerDynamic(
                new BeanDefinition<>(NeedsDependency.class, "needsDependency", Scope.SINGLETON));
        container.wireFactories();

        NeedsDependency bean = container.resolve(NeedsDependency.class);

        assertNotNull(bean, "The bean must be created even when its definition carries no constructor metadata");
        assertNotNull(bean.dependency, "The constructor argument must be injected by the reflection fallback");
    }

    static class Dependency {
    }

    static class NeedsDependency {
        final Dependency dependency;

        NeedsDependency(Dependency dependency) {
            this.dependency = dependency;
        }
    }
}
