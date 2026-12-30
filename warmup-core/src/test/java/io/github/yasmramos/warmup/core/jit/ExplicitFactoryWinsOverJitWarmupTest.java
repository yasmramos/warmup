package io.github.yasmramos.warmup.core.jit;

import io.github.yasmramos.warmup.core.container.Container;
import io.github.yasmramos.warmup.core.container.ContainerConfig;
import io.github.yasmramos.warmup.core.registry.BeanDefinition;
import io.github.yasmramos.warmup.core.scope.Scope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression: a background JIT compilation that finishes after an explicit factory was
 * registered must not replace it. The supplier-based registration path
 * ({@code register(name, type, supplier, scope)}) registers the definition first and the
 * factory second, so the warmup compiled from the definition's empty dependency list
 * used to win the race and bypass the supplier.
 */
class ExplicitFactoryWinsOverJitWarmupTest {

    private Container container;

    @BeforeEach
    void setUp() {
        container = new Container(
                ContainerConfig.builder().autoDiscoverFactories(false).build(),
                new ImmediateJitCompiler());
    }

    @AfterEach
    void tearDown() {
        container.shutdown();
    }

    @Test
    void registerFactory_isNotReplacedByBackgroundJitWarmup() {
        container.registerDynamic(new BeanDefinition<>(SupplierBean.class, "supplierBean", Scope.PROTOTYPE));
        container.registerFactory("supplierBean", SupplierBean.class, deps -> new SupplierBean("supplier"));

        SupplierBean bean = container.resolve(SupplierBean.class);

        assertEquals("supplier", bean.source,
                "A factory registered through registerFactory must survive a background JIT compilation");
    }

    @Test
    void reload_keepsExplicitFactory() {
        container.registerDynamic(new BeanDefinition<>(SupplierBean.class, "supplierBean", Scope.PROTOTYPE));
        container.registerFactory("supplierBean", SupplierBean.class, deps -> new SupplierBean("supplier"));

        assertTrue(container.reload("supplierBean"), "reload() must report the bean as reloaded");

        SupplierBean bean = container.resolve(SupplierBean.class);

        assertEquals("supplier", bean.source,
                "reload() must not recompile an explicit factory away: hot reload evicts instances, "
                + "not externally provided factories");
    }

    static class SupplierBean {
        final String source;

        SupplierBean(String source) {
            this.source = source;
        }
    }

    /**
     * Completes every compilation on the calling thread so the warmup result is
     * published before the bean is created, making the race deterministic.
     */
    private static final class ImmediateJitCompiler implements JITCompiler {

        @Override
        public <T> CompiledFactory<T> compile(Class<T> beanClass, Class<?>... dependencyClasses) {
            return markerFactory();
        }

        @Override
        public <T> CompletableFuture<CompiledFactory<T>> compileAsync(
                Class<T> beanClass, Class<?>... dependencyClasses) {
            return CompletableFuture.completedFuture(markerFactory());
        }

        @Override
        public <T> CompletableFuture<CompiledFactory<T>> compileAsync(
                Class<T> beanClass, ExecutorService executor, Class<?>... dependencyClasses) {
            return CompletableFuture.completedFuture(markerFactory());
        }

        @Override
        public boolean hasCompiledFactory(Class<?> beanClass) {
            return false;
        }

        @Override
        public <T> Optional<CompiledFactory<T>> getCachedFactory(Class<T> beanClass) {
            return Optional.empty();
        }

        @Override
        public boolean unloadFactory(Class<?> beanClass) {
            return false;
        }

        @Override
        public CompilationStats getStats() {
            return new CompilationStats(0, 0, 0, 0, 0);
        }

        @Override
        public void clear() {
            // Nothing cached
        }

        @SuppressWarnings("unchecked")
        private static <T> CompiledFactory<T> markerFactory() {
            return (CompiledFactory<T>) (CompiledFactory<SupplierBean>) deps -> new SupplierBean("jit");
        }
    }
}
