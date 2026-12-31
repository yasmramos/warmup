package io.github.yasmramos.warmup.core.registry;

import io.github.yasmramos.warmup.core.annotation.Internal;
import io.github.yasmramos.warmup.core.exception.AmbiguousBeanException;
import io.github.yasmramos.warmup.core.jit.CompiledFactory;
import io.github.yasmramos.warmup.core.lifecycle.LifecycleCallbacks;
import io.github.yasmramos.warmup.core.scope.ScopeHandler;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.lang.invoke.VarHandle;
import java.lang.invoke.MethodHandles;
import java.util.Optional;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Thread-safe implementation of BeanRegistry using lock-free data structures.
 * 
 * Features:
 * - O(1) lookup using ConcurrentHashMap
 * - Separate storage for definitions and instances (memory efficient)
 * - Supports singleton caching and prototype factories
 * - Experimental: indexed access for integer-based fast path (avoids String hashing)
 * - Pre-computed ResolvedBeanDefinition wrappers for single-lookup resolution
 */
@Internal
public class BeanRegistryImpl implements BeanRegistry {

    // No-op hook reused by the 2-arg overloads so they allocate no lambda per call.
    private static final Consumer<Object> NO_AFTER_CREATE = instance -> { };

    // Bean definitions indexed by name
    private final ConcurrentMap<String, BeanDefinition<?>> definitionsByName = new ConcurrentHashMap<>();
    
    // Pre-computed resolved bean definitions indexed by name (for single-lookup resolution)
    private final ConcurrentMap<String, ResolvedBeanDefinition<?>> resolvedByName = new ConcurrentHashMap<>();
    
    // Bean definitions indexed by type for quick type-based lookup
    private final ConcurrentMap<Class<?>, BeanDefinition<?>> definitionsByType = new ConcurrentHashMap<>();
    
    // Track all bean names per type for ambiguity detection
    private final ConcurrentMap<Class<?>, List<String>> allBeansByType = new ConcurrentHashMap<>();
    
    // Cached singleton instances
    private final ConcurrentMap<String, Object> singletonInstances = new ConcurrentHashMap<>();
    
    // Type-to-name mapping for resolving conflicts
    private final ConcurrentMap<Class<?>, String> typeToNameMap = new ConcurrentHashMap<>();
    
    // Experimental: Index-based resolution support
    // Maps bean name to integer index for fast indexed access
    private final ConcurrentMap<String, Integer> nameToIndex = new ConcurrentHashMap<>();
    // Atomic counter for assigning unique indices
    private final AtomicInteger nextIndex = new AtomicInteger(0);
    // Array-backed storage for singleton instances indexed by integer
    // Using Object[] with VarHandle for cheaper reads than AtomicReferenceArray volatile access
    // VarHandle.getOpaque provides acquire semantics for safe publication without full volatile cost
    private volatile Object[] singletonInstancesByIndex = new Object[64];
    // Parallel array of resolved definitions keyed by the same integer index.
    // Enables scope-aware indexed resolution: singletons read the cached-instance
    // array, prototypes read their definition (and compiled factory) from here.
    private volatile ResolvedBeanDefinition<?>[] definitionsByIndex = new ResolvedBeanDefinition<?>[64];
    // VarHandle for array element access with acquire/release semantics
    private static final VarHandle ARRAY_ELEMENT_HANDLE;
    static {
        try {
            ARRAY_ELEMENT_HANDLE = MethodHandles.arrayElementVarHandle(Object[].class);
        } catch (IllegalArgumentException e) {
            throw new RuntimeException("Failed to initialize VarHandle", e);
        }
    }

    // Registered scope handlers by name
    private final ConcurrentMap<String, ScopeHandler> scopeHandlers = new ConcurrentHashMap<>();

    @Override
    public <T> void register(BeanDefinition<T> definition) {
        String name = definition.name();
        
        // Check for duplicate registration
        if (definitionsByName.containsKey(name)) {
            throw new IllegalStateException("Bean already registered with name: " + name);
        }
        
        // Assign index for indexed resolution
        int index = nextIndex.getAndIncrement();
        nameToIndex.put(name, index);
        
        // Grow the index array if needed
        ensureCapacity(index + 1);
        
        // Pre-resolve dependency indices for fast path resolution
        // This caches the bean index for each String-named dependency
        Object[] dependencies = definition.dependencies();
        int[] depIndices = definition.dependencyIndices();
        for (int i = 0; i < dependencies.length; i++) {
            Object dep = dependencies[i];
            if (dep instanceof String depName) {
                // Try to resolve the index immediately
                Integer depIndex = nameToIndex.get(depName);
                if (depIndex != null) {
                    // Dependency already registered, cache its index
                    depIndices[i] = depIndex;
                } else {
                    // Dependency not yet registered, leave as -1 for lazy resolution
                    // Will be resolved on first creation if still -1
                    depIndices[i] = -1;
                }
            } else {
                // Direct object reference, mark with -2 (no index lookup needed)
                depIndices[i] = -2;
            }
        }
        
        // Register by name (with cached index)
        definitionsByName.put(name, definition);
        
        // Create and cache the ResolvedBeanDefinition with pre-computed index
        ResolvedBeanDefinition<T> resolvedDef = new ResolvedBeanDefinition<>(definition, index);
        resolvedByName.put(name, resolvedDef);
        // Publish the definition in the index-parallel array for scope-aware
        // indexed resolution (prototypes never appear in the instance array).
        setDefinitionByIndex(index, resolvedDef);
        
        // Track all beans of this type for ambiguity detection
        allBeansByType.computeIfAbsent(definition.type(), k -> new ArrayList<>()).add(name);
        
        // Register by type (primary beans override non-primary)
        definitionsByType.compute(definition.type(), (type, existing) -> {
            if (existing == null || definition.isPrimary()) {
                typeToNameMap.put(type, name);
                return definition;
            }
            return existing;
        });

        // Also index the bean under every assignable interface and supertype. Without this,
        // interface-based lookup (warmup.get(PaymentProcessor.class)) and collection injection
        // (List<PaymentProcessor>) would never see beans declared as their concrete type.
        for (Class<?> assignable : assignableInterfacesAndSuperclasses(definition.type())) {
            allBeansByType.computeIfAbsent(assignable, k -> new ArrayList<>()).add(name);
            definitionsByType.compute(assignable, (type, existing) -> {
                if (existing == null || definition.isPrimary()) {
                    typeToNameMap.put(assignable, name);
                    return definition;
                }
                return existing;
            });
        }
    }
    
    /**
     * Ensures the singletonInstancesByIndex array can hold at least minCapacity elements.
     * Thread-safe growth using CAS on the array reference with acquire/release semantics.
     */
    private void ensureCapacity(int minCapacity) {
        while (singletonInstancesByIndex.length < minCapacity) {
            Object[] current = singletonInstancesByIndex;
            int newSize = Math.max(minCapacity, current.length * 2);
            Object[] newArray = new Object[newSize];
            
            // Copy existing elements using volatile read for safety
            for (int i = 0; i < current.length; i++) {
                Object value = ARRAY_ELEMENT_HANDLE.getOpaque(current, i);
                if (value != null) {
                    ARRAY_ELEMENT_HANDLE.setRelease(newArray, i, value);
                }
            }
            
            // Grow the parallel definitions array in lockstep so both arrays
            // always share the same capacity and index semantics.
            ResolvedBeanDefinition<?>[] currentDefs = definitionsByIndex;
            ResolvedBeanDefinition<?>[] newDefs = java.util.Arrays.copyOf(currentDefs, newSize);

            // CAS to replace the array references
            synchronized (this) {
                if (singletonInstancesByIndex == current) {
                    singletonInstancesByIndex = newArray;
                    definitionsByIndex = newDefs;
                    break;
                }
            }
            // Another thread updated it, retry with the new array
        }
    }

    /**
     * Stores a resolved bean definition in the index-parallel array so that
     * scope-aware indexed resolution can find prototypes (which are never
     * present in the cached-instance array). Registration is single-writer per
     * index, so a plain volatile-array write is safe here.
     *
     * @param index the bean index assigned during registration
     * @param resolvedDef the pre-computed resolved definition
     */
    public void setDefinitionByIndex(int index, ResolvedBeanDefinition<?> resolvedDef) {
        ResolvedBeanDefinition<?>[] arr = definitionsByIndex;
        if (index >= 0 && index < arr.length) {
            arr[index] = resolvedDef;
        }
    }

    /**
     * Returns the resolved bean definition stored at the given index, or null
     * if out of range. Used by the container's scope-aware indexed fast path.
     *
     * @param <T> the bean type
     * @param index the bean index
     * @return the resolved definition at that index, or null
     */
    @SuppressWarnings("unchecked")
    public <T> ResolvedBeanDefinition<T> getResolvedByIndex(int index) {
        ResolvedBeanDefinition<?>[] arr = definitionsByIndex;
        if (index < 0 || index >= arr.length) {
            return null;
        }
        return (ResolvedBeanDefinition<T>) arr[index];
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Optional<BeanDefinition<T>> getDefinition(String name) {
        BeanDefinition<?> definition = definitionsByName.get(name);
        if (definition == null) {
            return Optional.empty();
        }
        return Optional.of((BeanDefinition<T>) definition);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> BeanDefinition<T> getDefinitionOrNull(String name) {
        return (BeanDefinition<T>) definitionsByName.get(name);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Optional<BeanDefinition<T>> getDefinitionByType(Class<T> type) {
        List<String> beanNames = allBeansByType.get(type);
        if (beanNames == null || beanNames.isEmpty()) {
            return Optional.empty();
        }
        
        // Check for ambiguity: multiple beans of same type without @Primary
        if (beanNames.size() > 1) {
            // Check if there's exactly one primary
            long primaryCount = beanNames.stream()
                .map(name -> definitionsByName.get(name))
                .filter(def -> def != null && def.isPrimary())
                .count();
            
            if (primaryCount == 0) {
                // No primary bean found - throw ambiguity exception
                throw new AmbiguousBeanException(type, beanNames);
            }
            // If there's exactly one primary, it will be in definitionsByType
            // If there are multiple primaries, that's an error in registration
        }
        
        BeanDefinition<?> definition = definitionsByType.get(type);
        if (definition == null) {
            return Optional.empty();
        }
        return Optional.of((BeanDefinition<T>) definition);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> BeanDefinition<T> getDefinitionByTypeOrNull(Class<T> type) {
        try {
            return getDefinitionByType(type).orElse(null);
        } catch (AmbiguousBeanException e) {
            throw e; // Re-throw ambiguity exception
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getInstance(String name, Supplier<T> factory) {
        BeanDefinition<?> definition = definitionsByName.get(name);
        if (definition == null) {
            throw new IllegalStateException("Bean not found: " + name);
        }

        return getInstance((BeanDefinition<T>) definition, factory);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getInstance(BeanDefinition<T> definition, Supplier<T> factory) {
        return getInstance(definition, factory, NO_AFTER_CREATE);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getInstance(BeanDefinition<T> definition, Supplier<T> factory,
                             Consumer<? super T> afterCreate) {
        String name = definition.name();

        return switch (definition.scope()) {
            case SINGLETON -> {
                // Fast path: instance already exists
                T instance = (T) singletonInstances.get(name);
                if (instance != null) {
                    yield instance;
                }
                
                // ComputeIfAbsent ensures thread-safe lazy initialization
                // Init callback is applied INSIDE the lambda to prevent publishing uninitialized instances
                instance = (T) singletonInstances.computeIfAbsent(name, k -> {
                    T newInstance = factory.get();
                    // Also write to indexed array for fast indexed resolution using release semantics
                    Integer idx = nameToIndex.get(name);
                    if (idx != null && idx >= 0 && idx < singletonInstancesByIndex.length) {
                        ARRAY_ELEMENT_HANDLE.setRelease(singletonInstancesByIndex, idx, newInstance);
                    }
                    // Inject deferred (@Lazy) dependencies before @PostConstruct
                    afterCreate.accept(newInstance);
                    // Apply init callback BEFORE returning the instance (inside the lock)
                    applyInitCallback(newInstance, definition);
                    return newInstance;
                });
                
                yield instance;
            }
            case PROTOTYPE -> {
                // Always create new instance for prototype scope
                T instance = factory.get();
                afterCreate.accept(instance);
                // Only apply init callback if the bean has lifecycle callbacks defined
                if (definition.lifecycle().onInit() != null) {
                    definition.lifecycle().onInit().onInit(instance);
                }
                yield instance;
            }
            case CUSTOM -> {
                // Delegate to the registered ScopeHandler for custom scope semantics
                String scopeName = definition.scopeName();
                if (scopeName == null || scopeName.isEmpty()) {
                    // Fallback to prototype behavior if no scope name is specified
                    T instance = factory.get();
                    afterCreate.accept(instance);
                    if (definition.lifecycle().onInit() != null) {
                        definition.lifecycle().onInit().onInit(instance);
                    }
                    yield instance;
                }
                
                ScopeHandler handler = scopeHandlers.get(scopeName);
                if (handler == null) {
                    throw new IllegalStateException("No ScopeHandler registered for scope name: " + scopeName);
                }
                
                T instance = handler.get(name, () -> {
                    T newInstance = factory.get();
                    afterCreate.accept(newInstance);
                    // Apply init callback when creating a new instance in the custom scope
                    if (definition.lifecycle().onInit() != null) {
                        definition.lifecycle().onInit().onInit(newInstance);
                    }
                    return newInstance;
                });
                yield instance;
            }
        };
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getInstance(BeanDefinition<T> definition, CompiledFactory<T> factory) {
        return getInstance(definition, factory, NO_AFTER_CREATE);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getInstance(BeanDefinition<T> definition, CompiledFactory<T> factory,
                             Consumer<? super T> afterCreate) {
        String name = definition.name();

        return switch (definition.scope()) {
            case SINGLETON -> {
                // Fast path: instance already exists
                T instance = (T) singletonInstances.get(name);
                if (instance != null) {
                    yield instance;
                }
                
                // ComputeIfAbsent ensures thread-safe lazy initialization
                // Init callback is applied INSIDE the lambda to prevent publishing uninitialized instances
                instance = (T) singletonInstances.computeIfAbsent(name, k -> {
                    T newInstance = factory.get();
                    // Also write to indexed array for fast indexed resolution using release semantics
                    Integer idx = nameToIndex.get(name);
                    if (idx != null && idx >= 0 && idx < singletonInstancesByIndex.length) {
                        ARRAY_ELEMENT_HANDLE.setRelease(singletonInstancesByIndex, idx, newInstance);
                    }
                    // Inject deferred (@Lazy) dependencies before @PostConstruct
                    afterCreate.accept(newInstance);
                    // Apply init callback BEFORE returning the instance (inside the lock)
                    applyInitCallback(newInstance, definition);
                    return newInstance;
                });
                
                yield instance;
            }
            case PROTOTYPE -> {
                // Always create new instance for prototype scope
                // Use factory.get() directly to avoid Object[] allocation when wired
                T instance = factory.get();
                afterCreate.accept(instance);
                // Only apply init callback if the bean has lifecycle callbacks defined
                if (definition.lifecycle().onInit() != null) {
                    definition.lifecycle().onInit().onInit(instance);
                }
                yield instance;
            }
            case CUSTOM -> {
                // Delegate to the registered ScopeHandler for custom scope semantics
                String scopeName = definition.scopeName();
                if (scopeName == null || scopeName.isEmpty()) {
                    // Fallback to prototype behavior if no scope name is specified
                    T instance = factory.get();
                    afterCreate.accept(instance);
                    if (definition.lifecycle().onInit() != null) {
                        definition.lifecycle().onInit().onInit(instance);
                    }
                    yield instance;
                }
                
                ScopeHandler handler = scopeHandlers.get(scopeName);
                if (handler == null) {
                    throw new IllegalStateException("No ScopeHandler registered for scope name: " + scopeName);
                }
                
                T instance = handler.get(name, () -> {
                    T newInstance = factory.get();
                    afterCreate.accept(newInstance);
                    // Apply init callback when creating a new instance in the custom scope
                    if (definition.lifecycle().onInit() != null) {
                        definition.lifecycle().onInit().onInit(newInstance);
                    }
                    return newInstance;
                });
                yield instance;
            }
        };
    }

    @Override
    public boolean hasInstance(String name) {
        return singletonInstances.containsKey(name);
    }

    @Override
    public boolean remove(String name) {
        BeanDefinition<?> definition = definitionsByName.remove(name);
        if (definition != null) {
            // Destroy the instance: an explicit @PreDestroy callback, or close() for an
            // AutoCloseable bean that declares none.
            Object instance = singletonInstances.get(name);
            if (instance != null) {
                destroyInstance(instance, definition);
            }
            
            // Remove cached instance from both maps
            singletonInstances.remove(name);
            Integer idx = nameToIndex.remove(name);
            if (idx != null && idx >= 0 && idx < singletonInstancesByIndex.length) {
                ARRAY_ELEMENT_HANDLE.setRelease(singletonInstancesByIndex, idx, null);
            }
            // Remove type mapping if this was the primary bean
            if (definition.isPrimary()) {
                typeToNameMap.remove(definition.type());
            }
            // Invalidate cached instance in ResolvedBeanDefinition to prevent stale references
            ResolvedBeanDefinition<?> resolvedDef = resolvedByName.get(name);
            if (resolvedDef != null) {
                resolvedDef.setCachedInstance(null);
            }
            return true;
        }
        return false;
    }

    @Override
    public boolean evictInstance(String name) {
        Object instance = singletonInstances.remove(name);
        if (instance != null) {
            BeanDefinition<?> definition = definitionsByName.get(name);
            if (definition != null) {
                destroyInstance(instance, definition);
            }
            // Also evict from indexed array
            Integer idx = nameToIndex.get(name);
            if (idx != null && idx >= 0 && idx < singletonInstancesByIndex.length) {
                ARRAY_ELEMENT_HANDLE.setRelease(singletonInstancesByIndex, idx, null);
            }
            return true;
        }
        return false;
    }

    @Override
    public void clear() {
        // Destroy beans in reverse-dependency order: a bean is destroyed before the beans
        // it depends on, so its dependencies are still alive while @PreDestroy runs. Each
        // destroy callback is also guarded: one failing bean must not skip the remaining
        // shutdown work, so failures are collected and thrown as a single aggregate after
        // every callback has been attempted.
        List<Throwable> destroyFailures = new ArrayList<>();
        for (String name : destructionOrder()) {
            BeanDefinition<?> definition = definitionsByName.get(name);
            if (definition == null) {
                continue;
            }
            Object instance = singletonInstances.get(name);
            if (instance == null) {
                continue;
            }
            try {
                destroyInstance(instance, definition);
            } catch (Throwable t) {
                destroyFailures.add(new IllegalStateException(
                        "Destroy callback failed for bean '" + name + "': " + t.getMessage(), t));
            }
        }
        
        // Invalidate cached instances in all ResolvedBeanDefinitions before clearing
        resolvedByName.values().forEach(resolvedDef -> resolvedDef.setCachedInstance(null));
        
        singletonInstances.clear();
        // Clear indexed array using release semantics
        for (int i = 0; i < singletonInstancesByIndex.length; i++) {
            ARRAY_ELEMENT_HANDLE.setRelease(singletonInstancesByIndex, i, null);
        }
        definitionsByName.clear();
        resolvedByName.clear();
        // Clear the index-parallel definitions array so stale entries from a
        // previous registration generation are never visible after clear().
        java.util.Arrays.fill(definitionsByIndex, null);
        definitionsByType.clear();
        typeToNameMap.clear();
        allBeansByType.clear();
        nameToIndex.clear();
        nextIndex.set(0);

        if (!destroyFailures.isEmpty()) {
            IllegalStateException aggregate = new IllegalStateException(
                    destroyFailures.size() + " bean(s) failed during destruction");
            destroyFailures.forEach(aggregate::addSuppressed);
            throw aggregate;
        }
    }

    /**
     * Computes the order in which beans must be destroyed.
     *
     * <p>If bean A lists bean B among its dependencies, B must outlive A: B is created
     * first and destroyed last. Starting from a registration-ordered key set, a depth-first
     * traversal produces a post-order (dependencies first, dependent last) which is then
     * reversed, yielding dependents-first destruction order. Dependency cycles (possible
     * with lazy / forward references) are broken by skipping nodes that are already being
     * visited.</p>
     *
     * @return destruction order: the bean at index 0 is destroyed before the bean at index 1
     */
    private List<String> destructionOrder() {
        List<String> beansInRegistrationOrder = new ArrayList<>(definitionsByName.keySet());
        beansInRegistrationOrder.sort(Comparator.comparingInt(
                name -> nameToIndex.getOrDefault(name, 0)));

        List<String> postOrder = new ArrayList<>(beansInRegistrationOrder.size());
        Set<String> visiting = new HashSet<>();
        Set<String> done = new HashSet<>();

        for (String name : beansInRegistrationOrder) {
            visitForDestruction(name, visiting, done, postOrder);
        }
        Collections.reverse(postOrder);
        return postOrder;
    }

    private void visitForDestruction(String name, Set<String> visiting, Set<String> done,
                                     List<String> postOrder) {
        if (visiting.contains(name) || done.contains(name)) {
            return;
        }
        visiting.add(name);
        BeanDefinition<?> definition = definitionsByName.get(name);
        if (definition != null) {
            for (Object dep : definition.dependencies()) {
                if (!(dep instanceof String depName) || CollectionDependency.isMarker(depName)) {
                    continue;
                }
                if (definitionsByName.containsKey(depName)) {
                    visitForDestruction(depName, visiting, done, postOrder);
                }
            }
        }
        visiting.remove(name);
        done.add(name);
        postOrder.add(name);
    }

    /**
     * Collects every interface and superclass a bean type is assignable to (excluding
     * {@code Object} and {@code this} type itself). Used to index beans for interface-based
     * lookup and collection injection.
     */
    private static Set<Class<?>> assignableInterfacesAndSuperclasses(Class<?> type) {
        Set<Class<?>> result = new LinkedHashSet<>();
        collectAssignableTypes(type, result);
        return result;
    }

    private static void collectAssignableTypes(Class<?> type, Set<Class<?>> out) {
        for (Class<?> iface : type.getInterfaces()) {
            if (out.add(iface)) {
                collectAssignableTypes(iface, out);
            }
        }
        Class<?> superclass = type.getSuperclass();
        if (superclass != null && superclass != Object.class && out.add(superclass)) {
            collectAssignableTypes(superclass, out);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> java.util.List<BeanDefinition<T>> getAllDefinitionsByType(Class<T> type) {
        List<String> beanNames = allBeansByType.get(type);
        if (beanNames == null || beanNames.isEmpty()) {
            return new ArrayList<>();
        }
        List<BeanDefinition<T>> result = new ArrayList<>(beanNames.size());
        for (String name : beanNames) {
            BeanDefinition<?> def = definitionsByName.get(name);
            if (def != null) {
                result.add((BeanDefinition<T>) def);
            }
        }
        return result;
    }

    @Override
    public int size() {
        return definitionsByName.size();
    }

    @Override
    public boolean contains(String name) {
        return definitionsByName.containsKey(name);
    }

    @Override
    public Set<String> getAllNames() {
        return definitionsByName.keySet();
    }

    @Override
    public Set<String> getBeanNames() {
        return definitionsByName.keySet();
    }

    /**
     * Registers a custom scope handler with the given name.
     * 
     * @param name the name of the scope
     * @param handler the scope handler implementation
     */
    public void registerScope(String name, ScopeHandler handler) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("Scope name cannot be null or empty");
        }
        if (handler == null) {
            throw new IllegalArgumentException("Scope handler cannot be null");
        }
        scopeHandlers.put(name, handler);
    }

    /**
     * Retrieves a registered scope handler by name.
     * 
     * @param name the name of the scope
     * @return the scope handler, or null if not found
     */
    public ScopeHandler getScopeHandler(String name) {
        return scopeHandlers.get(name);
    }
    
    @Override
    @SuppressWarnings("unchecked")
    public <T> T getIfPresent(String name) {
        return (T) singletonInstances.get(name);
    }
    
    @Override
    @SuppressWarnings("unchecked")
    public <T> T getIfPresent(int index) {
        // Read volatile reference once for consistent view
        Object[] arr = singletonInstancesByIndex;
        if (index < 0 || index >= arr.length) {
            return null;
        }
        // Use getOpaque for cheaper read than volatile get, with acquire semantics for safe publication
        return (T) ARRAY_ELEMENT_HANDLE.getOpaque(arr, index);
    }
    
    @Override
    public int indexOf(String name) {
        Integer index = nameToIndex.get(name);
        return index != null ? index : -1;
    }
    
    /**
     * Finalizes registration by resolving all pending dependency indices that were left as -1
     * due to forward references during initial registration. This method should be called once
     * after all beans have been registered to ensure all dependency indices are pre-computed.
     * 
     * After this call, the lazy resolution path in resolveDependencies() should rarely execute,
     * serving only as a safeguard for dynamic forward references.
     */
    public void finalizeRegistration() {
        // Iterate over all definitions and resolve any remaining -1 indices
        for (BeanDefinition<?> definition : definitionsByName.values()) {
            Object[] dependencies = definition.dependencies();
            int[] depIndices = definition.dependencyIndices();
            
            for (int i = 0; i < dependencies.length; i++) {
                if (depIndices[i] == -1) {
                    Object dep = dependencies[i];
                    if (dep instanceof String depName) {
                        // Try to resolve the index now that all beans are registered
                        Integer resolvedIdx = nameToIndex.get(depName);
                        if (resolvedIdx != null) {
                            depIndices[i] = resolvedIdx;
                        }
                        // Leave as -1 if still not found (dynamic/forward reference safeguard)
                    }
                }
            }
        }
    }
    
    /**
     * Sets a singleton instance directly in the indexed array by its bean index.
     * This is used to populate the indexed array when a singleton is created,
     * ensuring that indexed lookups are hits rather than falling back to name-based lookup.
     * 
     * @param index the bean index
     * @param instance the singleton instance
     */
    @Override
    public void setInstanceByIndex(int index, Object instance) {
        if (index >= 0 && index < singletonInstancesByIndex.length) {
            ARRAY_ELEMENT_HANDLE.setRelease(singletonInstancesByIndex, index, instance);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> ResolvedBeanDefinition<T> getResolvedOrNull(String name) {
        return (ResolvedBeanDefinition<T>) resolvedByName.get(name);
    }

    /**
     * Applies initialization callback to a bean instance.
     */
    @SuppressWarnings("unchecked")
    private <T> void applyInitCallback(T instance, BeanDefinition<T> definition) {
        if (definition.hasLifecycle() && definition.lifecycle().onInit() != null) {
            definition.lifecycle().onInit().onInit(instance);
        }
    }

    /**
     * Applies destruction callback to a bean instance.
     */
    @SuppressWarnings("unchecked")
    private <T> void applyDestroyCallback(Object instance, BeanDefinition<?> definition) {
        if (definition.hasLifecycle() && definition.lifecycle().onDestroy() != null) {
            ((LifecycleCallbacks<Object>) definition.lifecycle()).onDestroy().onDestroy(instance);
        }
    }

    /**
     * Destroys a bean instance when the registry evicts it.
     *
     * <p>An explicit {@code @PreDestroy} callback always wins. When the bean
     * declares none but implements {@link AutoCloseable}, its {@code close()}
     * method is invoked so resources are released on shutdown without the user
     * having to register a callback. Beans that are neither are left untouched.</p>
     *
     * @param instance the bean instance being destroyed
     * @param definition the bean definition
     */
    private void destroyInstance(Object instance, BeanDefinition<?> definition) {
        if (definition.hasLifecycle() && definition.lifecycle().onDestroy() != null) {
            applyDestroyCallback(instance, definition);
            return;
        }
        if (instance instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                throw new IllegalStateException(
                        "close() failed for AutoCloseable bean '" + definition.name() + "': " + e.getMessage(), e);
            }
        }
    }
}
