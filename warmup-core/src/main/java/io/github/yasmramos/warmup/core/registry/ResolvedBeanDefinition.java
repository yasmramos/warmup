package io.github.yasmramos.warmup.core.registry;

import io.github.yasmramos.warmup.core.annotation.Internal;
import io.github.yasmramos.warmup.core.jit.CompiledFactory;
import io.github.yasmramos.warmup.core.lifecycle.LifecycleCallbacks;
import io.github.yasmramos.warmup.core.scope.Scope;

/**
 * Extended bean definition with cached resolution data for performance optimization.
 * 
 * This class wraps a BeanDefinition and adds mutable fields for caching:
 * - resolvedIndex: cached index for fast indexed singleton resolution
 * - resolvedFactory: cached CompiledFactory to avoid repeated factoryCache lookups
 * 
 * Thread Safety:
 * - Fields use volatile for safe publication across threads
 * - CAS operations ensure only one thread sets the cached values
 * 
 * @param <T> the bean type
 */
@Internal
public class ResolvedBeanDefinition<T> {
    
    /** The original immutable bean definition */
    private final BeanDefinition<T> definition;
    
    /** Cached index for fast indexed singleton resolution (-1 if not yet resolved) */
    private volatile int resolvedIndex = -1;
    
    /** Cached CompiledFactory to avoid repeated factoryCache lookups */
    private volatile CompiledFactory<T> resolvedFactory;
    
    /** Indicates if this bean comes from a compile-time generated factory */
    private volatile boolean compileTime = false;
    
    /** Indicates that factory.wire() was successfully applied and factory.get() is safe to call */
    private volatile boolean wired = false;

    /**
     * Constructor parameter types inferred from the bean class when the definition
     * carried no dependency metadata, or {@code null} when the definition describes
     * its own dependencies. Resolution uses them to build the factory arguments.
     */
    private volatile Class<?>[] inferredConstructorTypes;
    
    /** Pre-computed flag: true if this bean is PROTOTYPE scope, false otherwise */
    private final boolean isPrototype;

    /** Pre-computed flag: true if this bean is SINGLETON scope, false otherwise */
    private final boolean isSingleton;

    /** Pre-computed flag: true if any injection point is deferred (@Lazy) */
    private final boolean hasDeferredDependencies;

    /** Pre-computed flag: true if the definition declares an @PostConstruct callback */
    private final boolean hasOnInit;
    
    /** Pre-computed flag: true if this bean has pending warmup, false otherwise */
    private volatile boolean hasPendingWarmup = false;
    
    /** Cached singleton instance for fast-path resolution (null for PROTOTYPE scope) */
    private volatile T cachedInstance;

    /**
     * Pre-computed registry indices for each dependency slot of the wrapped
     * definition, or {@code null} when not yet flattened. A value of -1 means
     * "not resolved yet", -2 means "not a plain bean reference" (value/marker
     * dependency). Populated lazily by the container's dependency-flattening
     * pass so the hot wiring loop can skip string marker checks and index
     * lookups entirely.
     */
    private volatile int[] flatDepIndices;

    /**
     * Pre-computed {@code @DependsOn} names for this bean, or {@code null}
     * when not yet computed. An empty array means "no declared dependencies"
     * and lets the creation path skip the reflective merge entirely.
     */
    private volatile String[] dependsOnCache;

    /**
     * True when at least one constructor dependency slot is a plain bean-name
     * reference that is NOT a cached singleton (prototype dependency, not yet
     * instantiated dependency, or unresolved forward reference). When set, the
     * flattened fast path must fall back to per-slot name resolution for the
     * affected slots instead of assuming an indexed cache hit. Populated by the
     * container's dependency-flattening pass and lazily by the wiring loop.
     */
    private volatile boolean flatDepHasNonSingleton;
    
    public ResolvedBeanDefinition(BeanDefinition<T> definition) {
        this.definition = definition;
        this.isPrototype = definition != null && definition.scope() == Scope.PROTOTYPE;
        this.isSingleton = definition != null && definition.scope() == Scope.SINGLETON;
        this.hasDeferredDependencies = computeHasDeferredDependencies(definition);
        this.hasOnInit = definition != null && definition.lifecycle() != null
                && definition.lifecycle().onInit() != null;
    }

    private static boolean computeHasDeferredDependencies(BeanDefinition<?> definition) {
        if (definition == null) {
            return false;
        }
        for (InjectionPoint point : definition.injectionPoints()) {
            if (point.deferred()) {
                return true;
            }
        }
        return false;
    }
    
    /**
     * Creates a ResolvedBeanDefinition with pre-cached index.
     * This constructor avoids the lazy index computation overhead.
     * 
     * @param definition the original bean definition
     * @param index the pre-computed bean index
     */
    public ResolvedBeanDefinition(BeanDefinition<T> definition, int index) {
        this.definition = definition;
        this.resolvedIndex = index;
        this.isPrototype = definition.scope() == Scope.PROTOTYPE;
        this.isSingleton = definition.scope() == Scope.SINGLETON;
        this.hasDeferredDependencies = computeHasDeferredDependencies(definition);
        this.hasOnInit = definition.lifecycle() != null && definition.lifecycle().onInit() != null;
    }
    
    /**
     * Gets the original bean definition.
     */
    public BeanDefinition<T> getDefinition() {
        return definition;
    }
    
    /**
     * Gets the cached index. Returns -1 if not yet resolved.
     */
    public int getIndex() {
        return resolvedIndex;
    }
    
    /**
     * Gets or computes the cached index using CAS for thread-safe lazy initialization.
     */
    public int getOrComputeIndex(BeanRegistry registry) {
        int index = resolvedIndex;
        if (index == -1) {
            // Compute index and attempt to cache it
            int computedIndex = registry.indexOf(definition.name());
            // Use compareAndSet equivalent via VarHandle or synchronized for atomic update
            // Since we can't use CAS on volatile int directly, use synchronized for safety
            synchronized (this) {
                index = resolvedIndex;
                if (index == -1) {
                    resolvedIndex = computedIndex;
                    index = computedIndex;
                }
            }
        }
        return index;
    }
    
    /**
     * Gets or computes the cached factory using CAS for thread-safe lazy initialization.
     */
    @SuppressWarnings("unchecked")
    public CompiledFactory<T> getOrComputeFactory(java.util.Map<String, CompiledFactory<?>> factoryCache) {
        CompiledFactory<T> factory = resolvedFactory;
        if (factory == null) {
            // Compute factory lookup and attempt to cache it
            CompiledFactory<?> computedFactory = factoryCache.get(definition.name());
            // Use synchronized for thread-safe publication
            synchronized (this) {
                factory = resolvedFactory;
                if (factory == null) {
                    resolvedFactory = (CompiledFactory<T>) computedFactory;
                    factory = resolvedFactory;
                    // A JIT factory produced after the startup wiring pass was
                    // never wired to its dependency factories. Reset the stale
                    // wired flag so the lazy-wiring retry can wire THIS exact
                    // factory instance before the allocation-free get() path
                    // is used.
                    if (factory != null && !compileTime) {
                        this.wired = false;
                    }
                } else if (computedFactory != null && factory != computedFactory && !compileTime) {
                    // Late registration replaced the compiled factory: publish
                    // the new one and force a re-wire of the current instance.
                    resolvedFactory = (CompiledFactory<T>) computedFactory;
                    this.wired = false;
                    factory = resolvedFactory;
                }
            }
        }
        return factory;
    }
    
    /**
     * Directly sets the cached factory (used when factory is first discovered).
     */
    public void setResolvedFactory(CompiledFactory<T> factory) {
        this.resolvedFactory = factory;
        // The freshly installed factory has not been wired yet; drop any stale
        // wired flag so the lazy-wiring retry runs against this instance.
        if (factory != null && !compileTime) {
            this.wired = false;
        }
    }
    
    /**
     * Checks if this bean comes from a compile-time generated factory.
     * @return true if compile-time, false otherwise
     */
    public boolean isCompileTime() {
        return compileTime;
    }
    
    /**
     * Sets whether this bean comes from a compile-time generated factory.
     * @param compileTime true if compile-time, false otherwise
     */
    public void setCompileTime(boolean compileTime) {
        this.compileTime = compileTime;
    }
    
    /**
     * Checks if the factory has been successfully wired and factory.get() is safe to call.
     * @return true if wired, false otherwise
     */
    public boolean isWired() {
        return wired;
    }

    /**
     * Returns the constructor parameter types inferred from the bean class, or
     * {@code null} when the definition describes its own dependencies.
     *
     * @return the inferred dependency types, in constructor order
     */
    public Class<?>[] getInferredConstructorTypes() {
        return inferredConstructorTypes;
    }

    /**
     * Records the constructor parameter types inferred from the bean class.
     *
     * @param types the inferred dependency types, in constructor order
     */
    public void setInferredConstructorTypes(Class<?>[] types) {
        this.inferredConstructorTypes = types;
    }
    
    /**
     * Sets whether the factory has been successfully wired.
     * @param wired true if wired, false otherwise
     */
    public void setWired(boolean wired) {
        this.wired = wired;
    }
    
    /**
     * Gets the pre-computed dependency index array, or {@code null} when the
     * dependencies have not been flattened yet. See {@link #flatDepIndices}.
     */
    public int[] getFlatDepIndices() {
        return flatDepIndices;
    }

    /**
     * Sets the pre-computed dependency index array (container-internal API
     * used by the dependency-flattening pass).
     */
    public void setFlatDepIndices(int[] flatDepIndices) {
        this.flatDepIndices = flatDepIndices;
    }

    /**
     * Gets the cached {@code @DependsOn} names, or {@code null} when not yet
     * computed. An empty array means the bean declares no dependencies.
     */
    public String[] getDependsOnCache() {
        return dependsOnCache;
    }

    /**
     * Sets the cached {@code @DependsOn} names (container-internal API used
     * by the effective-depends-on computation).
     */
    public void setDependsOnCache(String[] dependsOnCache) {
        this.dependsOnCache = dependsOnCache;
    }

    /**
     * Checks whether any flattened dependency slot is a non-singleton
     * reference (prototype bean or not-yet-instantiated singleton). See
     * {@link #flatDepHasNonSingleton}.
     */
    public boolean hasFlatDepNonSingleton() {
        return flatDepHasNonSingleton;
    }

    /**
     * Marks that at least one flattened dependency slot is a non-singleton
     * reference (container-internal API used by the flattening pass and the
     * wiring loop).
     */
    public void setFlatDepHasNonSingleton(boolean flatDepHasNonSingleton) {
        this.flatDepHasNonSingleton = flatDepHasNonSingleton;
    }

    /**
     * Gets the cached singleton instance for fast-path resolution.
     * Returns null if not yet cached or if this is a PROTOTYPE bean.
     * 
     * @return the cached instance, or null if not available
     */
    public T getCachedInstance() {
        return cachedInstance;
    }
    
    /**
     * Sets the cached singleton instance after first creation.
     * Only called for SINGLETON/CUSTOM scope beans.
     * 
     * @param instance the created singleton instance
     */
    public void setCachedInstance(T instance) {
        this.cachedInstance = instance;
    }
    
    // Delegate all BeanDefinition methods for transparency
    
    public Class<T> type() {
        return definition.type();
    }
    
    public String name() {
        return definition.name();
    }
    
    public Scope scope() {
        return definition.scope();
    }
    
    public LifecycleCallbacks<T> lifecycle() {
        return definition.lifecycle();
    }
    
    public boolean isPrimary() {
        return definition.isPrimary();
    }
    
    public Object[] dependencies() {
        return definition.dependencies();
    }
    
    public boolean hasLifecycle() {
        return definition.hasLifecycle();
    }
    
    /**
     * Checks if this bean is PROTOTYPE scope.
     * This is a pre-computed flag to avoid enum comparison in hot paths.
     * 
     * @return true if PROTOTYPE, false otherwise
     */
    public boolean isPrototype() {
        return isPrototype;
    }
    
    /**
     * Checks if this bean has pending warmup compilation.
     * This is a pre-computed flag to avoid Set lookups in hot paths.
     * 
     * @return true if has pending warmup, false otherwise
     */
    public boolean hasPendingWarmup() {
        return hasPendingWarmup;
    }
    
    /**
     * Sets whether this bean has pending warmup compilation.
     * Called when registering a dynamic bean to mark it for lazy compilation.
     * 
     * @param hasPendingWarmup true if the bean has pending warmup, false otherwise
     */
    public void setHasPendingWarmup(boolean hasPendingWarmup) {
        this.hasPendingWarmup = hasPendingWarmup;
    }
    
    /**
     * Returns a sentinel instance representing a not-found bean definition.
     * Used by ClassValue to avoid null semantics which would cause recomputation.
     * 
     * @return the NOT_FOUND sentinel instance
     */
    @SuppressWarnings("unchecked")
    public static <T> ResolvedBeanDefinition<T> notFound() {
        return (ResolvedBeanDefinition<T>) ResolvedBeanDefinitionSentinel.NOT_FOUND_SENTINEL;
    }
    
    /**
     * Checks if this is the NOT_FOUND sentinel instance.
     * 
     * @return true if this is the sentinel, false otherwise
     */
    public boolean isNotFound() {
        return this.definition == null;
    }

    /**
     * Returns whether this bean is SINGLETON scoped.
     *
     * @return true for singletons
     */
    public boolean isSingleton() {
        return isSingleton;
    }

    /**
     * Returns whether any injection point of this bean is deferred ({@code @Lazy}).
     *
     * @return true when the bean needs a deferred-injection pass after creation
     */
    public boolean hasDeferredDependencies() {
        return hasDeferredDependencies;
    }

    /**
     * Returns whether the bean declares an {@code @PostConstruct} callback.
     *
     * @return true when an initialization callback must run after creation
     */
    public boolean hasOnInit() {
        return hasOnInit;
    }
}

// Package-private sentinel class to hold the NOT_FOUND instance
final class ResolvedBeanDefinitionSentinel {
    static final ResolvedBeanDefinition<?> NOT_FOUND_SENTINEL = new ResolvedBeanDefinition<>(null);
}
