package io.github.yasmramos.warmup.asm;

import io.github.yasmramos.warmup.core.annotation.Internal;
import io.github.yasmramos.warmup.core.jit.CompiledFactory;
import io.github.yasmramos.warmup.core.jit.CompilationException;
import io.github.yasmramos.warmup.core.jit.CompilationStats;
import io.github.yasmramos.warmup.core.jit.JITCompiler;
import org.objectweb.asm.*;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ASM-based JIT compiler for dynamic factory generation.
 *
 * Generates bytecode for CompiledFactory implementations at runtime. Features:
 * - Uses MethodHandles.Lookup.defineHiddenClass for efficient class definition
 * without per-bean ClassLoader - Thread-safe compilation cache - Background
 * compilation support via CompletableFuture
 *
 * Trade-offs: - Hidden classes allow individual unloading without ClassLoader
 * overhead - Cache stratification: L1 (compile-time), L2 (JIT), L3 (pending)
 */
@Internal
public class AsmJITCompiler implements JITCompiler {

    // Factory cache: bean class -> compiled factory
    private final ConcurrentHashMap<Class<?>, CompiledFactory<?>> factoryCache = new ConcurrentHashMap<>();

    // Pending compilations for async tracking
    private final ConcurrentHashMap<Class<?>, CompletableFuture<CompiledFactory<?>>> pendingCompilations = new ConcurrentHashMap<>();

    // Track hidden class holders for unloading (weak references allow GC)
    // Key: bean class, Value: the hidden class instance (held to prevent premature GC)
    private final ConcurrentHashMap<Class<?>, Class<?>> hiddenClasses = new ConcurrentHashMap<>();

    // Generation counter for hot-reload: avoids LinkageError by using unique class names per reload
    private final ConcurrentHashMap<Class<?>, AtomicLong> generationCounters = new ConcurrentHashMap<>();

    // Statistics
    private final AtomicLong totalCompilations = new AtomicLong(0);
    private final AtomicLong successfulCompilations = new AtomicLong(0);
    private final AtomicLong failedCompilations = new AtomicLong(0);
    private final AtomicLong totalCompilationTimeNs = new AtomicLong(0);

    @Override
    public <T> CompiledFactory<T> compile(Class<T> beanClass, Class<?>... dependencyClasses) throws CompilationException {
        // The generated factory hard-codes `new BeanType(dep0, dep1, ...)`, so it is
        // only valid when the class declares a constructor with exactly these parameter
        // types. Definitions registered without constructor metadata produce an empty
        // dependency list, and a no-arg factory for such a class fails with
        // NoSuchMethodError on first use, so report "no factory" and let the caller
        // fall back to reflection.
        if (!hasMatchingConstructor(beanClass, dependencyClasses)) {
            return null;
        }

        // Use computeIfAbsent to ensure thread-safe compilation without redundant work
        @SuppressWarnings("unchecked")
        CompiledFactory<T> factory = (CompiledFactory<T>) factoryCache.computeIfAbsent(beanClass, bc -> {
            long startTime = System.nanoTime();
            totalCompilations.incrementAndGet();

            try {
                // Get or create generation counter for this bean class (for hot-reload support)
                AtomicLong generationCounter = generationCounters.computeIfAbsent(bc, k -> new AtomicLong(0));
                long generation = generationCounter.incrementAndGet();

                // Generate bytecode with unique class name per generation to avoid LinkageError on reload
                byte[] bytecode = generateFactoryBytecode(beanClass, dependencyClasses, generation);

                // Use MethodHandles.Lookup.defineHiddenClass to define the factory without a custom ClassLoader
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(beanClass, MethodHandles.lookup());

                // Define as hidden class
                MethodHandles.Lookup factoryLookup =
                        lookup.defineHiddenClass(bytecode, true, MethodHandles.Lookup.ClassOption.NESTMATE);

                // Instantiate the factory through a method handle: the generated class is
                // ours, so no reflective invocation is needed to create it.
                CompiledFactory<T> result = (CompiledFactory<T>) factoryLookup
                        .findConstructor(factoryLookup.lookupClass(), MethodType.methodType(void.class))
                        .invoke();

                // Track hidden class reference for potential unload tracking
                hiddenClasses.put(beanClass, factoryLookup.lookupClass());

                successfulCompilations.incrementAndGet();
                totalCompilationTimeNs.addAndGet(System.nanoTime() - startTime);

                return result;
            } catch (Throwable e) {
                failedCompilations.incrementAndGet();
                if (e instanceof Error error) {
                    throw error;
                }
                throw new RuntimeException("Failed to compile factory for " + beanClass.getName(), e);
            }
        });

        return factory;
    }

    /**
     * Checks whether the bean declares a constructor whose parameter types match the
     * dependency list exactly, which is what the generated factory invokes.
     *
     * @param beanClass the bean class
     * @param dependencyClasses the dependency types, in injection order
     * @return {@code true} when the generated {@code new BeanType(...)} can be linked
     */
    private static boolean hasMatchingConstructor(Class<?> beanClass, Class<?>[] dependencyClasses) {
        int modifiers = beanClass.getModifiers();
        if (beanClass.isInterface() || beanClass.isArray() || beanClass.isPrimitive()
                || java.lang.reflect.Modifier.isAbstract(modifiers)) {
            return false;
        }
        try {
            beanClass.getDeclaredConstructor(dependencyClasses);
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> CompletableFuture<CompiledFactory<T>> compileAsync(Class<T> beanClass, Class<?>... dependencyClasses) {
        return compileAsync(beanClass, null, dependencyClasses);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> CompletableFuture<CompiledFactory<T>> compileAsync(Class<T> beanClass, ExecutorService executor, Class<?>... dependencyClasses) {
        // Check if already compiled
        CompiledFactory<T> cached = (CompiledFactory<T>) factoryCache.get(beanClass);
        if (cached != null) {
            return CompletableFuture.completedFuture(cached);
        }

        // Use computeIfAbsent to atomically check/create pending compilation
        @SuppressWarnings("unchecked")
        CompletableFuture<CompiledFactory<?>> future = pendingCompilations.computeIfAbsent(beanClass, bc -> {
            CompletableFuture<CompiledFactory<?>> newFuture = new CompletableFuture<>();

            Runnable compileTask = () -> {
                try {
                    CompiledFactory<T> factory = compile(beanClass, dependencyClasses);
                    newFuture.complete(factory);
                } catch (CompilationException e) {
                    newFuture.completeExceptionally(e);
                } finally {
                    pendingCompilations.remove(beanClass);
                }
            };

            if (executor != null) {
                executor.execute(() -> {
                    try {
                        compileTask.run();
                    } catch (Exception e) {
                        newFuture.completeExceptionally(e);
                    }
                });
            } else {
                CompletableFuture.supplyAsync(() -> {
                    try {
                        CompiledFactory<T> factory = compile(beanClass, dependencyClasses);
                        newFuture.complete(factory);
                        return factory;
                    } catch (CompilationException e) {
                        newFuture.completeExceptionally(e);
                        throw new CompletionException(e);
                    } finally {
                        pendingCompilations.remove(beanClass);
                    }
                });
            }

            return newFuture;
        });

        return (CompletableFuture<CompiledFactory<T>>) (CompletableFuture<?>) future;
    }

    @Override
    public boolean hasCompiledFactory(Class<?> beanClass) {
        return factoryCache.containsKey(beanClass);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Optional<CompiledFactory<T>> getCachedFactory(Class<T> beanClass) {
        return Optional.ofNullable((CompiledFactory<T>) factoryCache.get(beanClass));
    }

    @Override
    public boolean unloadFactory(Class<?> beanClass) {
        CompiledFactory<?> removed = factoryCache.remove(beanClass);
        Class<?> hiddenClass = hiddenClasses.remove(beanClass);

        // Hidden classes are unloaded when the Lookup and all instances become unreachable
        // Removing from the map allows GC to collect them
        return removed != null || hiddenClass != null;
    }

    @Override
    public CompilationStats getStats() {
        return new CompilationStats(
                totalCompilations.get(),
                successfulCompilations.get(),
                failedCompilations.get(),
                totalCompilationTimeNs.get(),
                factoryCache.size()
        );
    }

    @Override
    public void clear() {
        // Clear all caches - hidden classes will be GC'd when no longer referenced
        hiddenClasses.clear();
        factoryCache.clear();
        pendingCompilations.clear();
    }

    /**
     * Generates bytecode for a CompiledFactory implementation using ASM.
     *
     * Generated class structure: ``` public class BeanType$$WarmupFactory
     * implements CompiledFactory<BeanType> { public Object create(Object...
     * dependencies) { return new BeanType( (DependencyType1) dependencies[0],
     * (DependencyType2) dependencies[1], ... ); } } ```
     *
     * @param <T> the bean type
     * @param beanClass the bean class
     * @param dependencyClasses array of dependency classes
     * @return generated bytecode
     */
    public <T> byte[] generateFactoryBytecode(Class<T> beanClass, Class<?>[] dependencyClasses) {
        return generateFactoryBytecode(beanClass, dependencyClasses, 0);
    }

    /**
     * Generates bytecode for a CompiledFactory implementation using ASM.
     *
     * Generated class structure: ``` public class BeanType$$WarmupFactory$N
     * implements CompiledFactory<BeanType> { private Object dep0; private
     * Object dep1; ...
     *
     * public void wire(Object[] dependencies) { this.dep0 = (DependencyType1)
     * dependencies[0]; this.dep1 = (DependencyType2) dependencies[1]; ... }
     *
     * public Object get() { return new BeanType(dep0, dep1, ...); }
     *
     * public Object create(Object... dependencies) { return new BeanType(
     * (DependencyType1) dependencies[0], (DependencyType2) dependencies[1], ...
     * ); } } ```
     *
     * @param <T> the bean type
     * @param beanClass the bean class
     * @param dependencyClasses array of dependency classes
     * @param generation the generation number (used in class name to avoid
     * LinkageError on reload)
     * @return generated bytecode
     */
    public <T> byte[] generateFactoryBytecode(Class<T> beanClass, Class<?>[] dependencyClasses, long generation) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);

        String className = beanClass.getName().replace('.', '/') + "$$WarmupFactory$" + generation;
        String interfaceName = Type.getInternalName(CompiledFactory.class);
        String beanInternalName = Type.getInternalName(beanClass);

        // Class declaration: implements CompiledFactory<T>
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, className, null,
                "java/lang/Object", new String[]{interfaceName});

        // Declare fields for wired dependencies (one per dependency)
        // Fields are of type Object for simplicity; CHECKCAST in get() if needed
        for (int i = 0; i < dependencyClasses.length; i++) {
            cw.visitField(Opcodes.ACC_PRIVATE, "dep" + i, "Ljava/lang/Object;", null, null);
        }

        // Default constructor
        MethodVisitor ctor = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(1, 1);
        ctor.visitEnd();

        // wire method: public void wire(Object[] dependencies)
        MethodVisitor wv = cw.visitMethod(Opcodes.ACC_PUBLIC, "wire",
                "([Ljava/lang/Object;)V",
                null, null);
        wv.visitCode();

        // For each dependency: this.dep[i] = (DepType) dependencies[i]
        for (int i = 0; i < dependencyClasses.length; i++) {
            // Load 'this'
            wv.visitVarInsn(Opcodes.ALOAD, 0);

            // Load dependencies array
            wv.visitVarInsn(Opcodes.ALOAD, 1);

            // Push index
            wv.visitLdcInsn(i);

            // Load element: dependencies[i]
            wv.visitInsn(Opcodes.AALOAD);

            // Cast to (boxed) dependency type; the field is Object so primitives stay boxed
            emitBoxedCast(wv, dependencyClasses[i]);

            // Store in field: this.dep{i}
            wv.visitFieldInsn(Opcodes.PUTFIELD, className, "dep" + i, "Ljava/lang/Object;");
        }

        wv.visitInsn(Opcodes.RETURN);
        wv.visitMaxs(3, 2);
        wv.visitEnd();

        // get method: public Object get()
        MethodVisitor gv = cw.visitMethod(Opcodes.ACC_PUBLIC, "get",
                "()Ljava/lang/Object;",
                "()TT;", null);
        gv.visitCode();

        // Create new instance of bean
        gv.visitTypeInsn(Opcodes.NEW, beanInternalName);
        gv.visitInsn(Opcodes.DUP);

        // Push constructor arguments from wired fields
        for (int i = 0; i < dependencyClasses.length; i++) {
            // Load 'this'
            gv.visitVarInsn(Opcodes.ALOAD, 0);

            // Get field: this.dep{i}
            gv.visitFieldInsn(Opcodes.GETFIELD, className, "dep" + i, "Ljava/lang/Object;");

            // Cast to dependency type (fields are stored as Object)
            emitUnboxingCast(gv, dependencyClasses[i]);
        }

        // Invoke constructor
        String constructorDescriptor = Type.getMethodDescriptor(
                Type.VOID_TYPE,
                Arrays.stream(dependencyClasses).map(Type::getType).toArray(Type[]::new)
        );
        gv.visitMethodInsn(Opcodes.INVOKESPECIAL, beanInternalName, "<init>", constructorDescriptor, false);

        // Return the created instance
        gv.visitInsn(Opcodes.ARETURN);
        gv.visitMaxs(2 + dependencyClasses.length, 1);
        gv.visitEnd();

        // create method: public T create(Object... dependencies)
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "create",
                "([Ljava/lang/Object;)Ljava/lang/Object;",
                null, null);
        mv.visitCode();

        // Load 'this' not needed for static-like operation
        // Create new instance of bean
        mv.visitTypeInsn(Opcodes.NEW, beanInternalName);
        mv.visitInsn(Opcodes.DUP);

        // Push constructor arguments from dependencies array
        for (int i = 0; i < dependencyClasses.length; i++) {
            // Load dependencies array
            mv.visitVarInsn(Opcodes.ALOAD, 1);

            // Push index
            mv.visitLdcInsn(i);

            // Load element: dependencies[i]
            mv.visitInsn(Opcodes.AALOAD);

            // Cast to dependency type
            emitUnboxingCast(mv, dependencyClasses[i]);
        }

        // Invoke constructor
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, beanInternalName, "<init>", constructorDescriptor, false);

        // Return the created instance
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(2 + dependencyClasses.length, 2 + dependencyClasses.length);
        mv.visitEnd();

        // getBeanType method (default in interface, but we override for efficiency)
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "getBeanType",
                "()Ljava/lang/Class;",
                "()Ljava/lang/Class<T>;", null);
        mv.visitCode();
        mv.visitLdcInsn(Type.getType("L" + beanInternalName + ";"));
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();

        // getDependencyCount method
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "getDependencyCount",
                "()I", null, null);
        mv.visitCode();
        mv.visitLdcInsn(dependencyClasses.length);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();

        cw.visitEnd();

        return cw.toByteArray();
    }

    /**
     * Emits a {@code CHECKCAST} to the erased dependency type, keeping
     * primitive dependencies boxed. Used when the value is stored in an
     * {@code Object} slot (the {@code wire} method's fields), so a primitive is
     * safely represented by its wrapper.
     *
     * @param mv the method visitor
     * @param dependencyType the declared dependency type
     */
    private static void emitBoxedCast(MethodVisitor mv, Class<?> dependencyType) {
        Class<?> castTarget = dependencyType.isPrimitive() ? boxedType(dependencyType) : dependencyType;
        mv.visitTypeInsn(Opcodes.CHECKCAST, Type.getInternalName(castTarget));
    }

    /**
     * Emits a {@code CHECKCAST} followed by an unboxing call when the
     * dependency type is primitive, so the value on the stack matches the
     * constructor parameter descriptor. Reference types are cast as-is.
     *
     * @param mv the method visitor
     * @param dependencyType the declared dependency type
     */
    private static void emitUnboxingCast(MethodVisitor mv, Class<?> dependencyType) {
        if (!dependencyType.isPrimitive()) {
            mv.visitTypeInsn(Opcodes.CHECKCAST, Type.getInternalName(dependencyType));
            return;
        }
        Class<?> boxed = boxedType(dependencyType);
        mv.visitTypeInsn(Opcodes.CHECKCAST, Type.getInternalName(boxed));
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, Type.getInternalName(boxed),
                unboxMethodName(dependencyType), "()" + Type.getDescriptor(dependencyType), false);
    }

    private static Class<?> boxedType(Class<?> primitive) {
        if (primitive == int.class) {
            return Integer.class;
        } else if (primitive == long.class) {
            return Long.class;
        } else if (primitive == short.class) {
            return Short.class;
        } else if (primitive == byte.class) {
            return Byte.class;
        } else if (primitive == char.class) {
            return Character.class;
        } else if (primitive == boolean.class) {
            return Boolean.class;
        } else if (primitive == float.class) {
            return Float.class;
        } else if (primitive == double.class) {
            return Double.class;
        }
        throw new IllegalArgumentException("Not a primitive type: " + primitive);
    }

    private static String unboxMethodName(Class<?> primitive) {
        if (primitive == int.class) {
            return "intValue";
        } else if (primitive == long.class) {
            return "longValue";
        } else if (primitive == short.class) {
            return "shortValue";
        } else if (primitive == byte.class) {
            return "byteValue";
        } else if (primitive == char.class) {
            return "charValue";
        } else if (primitive == boolean.class) {
            return "booleanValue";
        } else if (primitive == float.class) {
            return "floatValue";
        } else if (primitive == double.class) {
            return "doubleValue";
        }
        throw new IllegalArgumentException("Not a primitive type: " + primitive);
    }
}
