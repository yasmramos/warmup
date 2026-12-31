package io.github.yasmramos.warmup.core.container;

import io.github.yasmramos.warmup.annotations.Inject;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Per-type plan for writing dependencies into {@code @Inject} fields and setters.
 *
 * <p>The container used to scan {@code getDeclaredFields()} and
 * {@code getDeclaredMethods()} on every injection and call
 * {@code setAccessible} each time. This class does that work once per type and
 * caches the result in a {@link ClassValue}, so a second bean of the same type
 * only pays a class-metadata lookup plus a handle invocation.</p>
 *
 * <p>Invocation goes through {@link VarHandle} and {@link MethodHandle}, which
 * the JIT can inline and which GraalVM native-image compiles without keeping
 * reflective metadata for the member. The reflective {@link Field#set} and
 * {@link Method#invoke} remain only as fallbacks for the two cases a handle
 * cannot serve: a primitive target that needs an unwrapping conversion the
 * handle does not perform, and a class whose module does not open its package
 * to Warmup.</p>
 *
 * @since 1.0.0
 */
final class InjectionPlan {

    private static final InjectionPlan EMPTY = new InjectionPlan(new Slot[0]);

    private static final ClassValue<InjectionPlan> PLANS = new ClassValue<>() {
        @Override
        protected InjectionPlan computeValue(Class<?> type) {
            return build(type);
        }
    };

    private final Slot[] slots;

    private InjectionPlan(Slot[] slots) {
        this.slots = slots;
    }

    /**
     * Returns the plan for a type, building it on first use.
     *
     * @param type the bean class
     * @return the plan, never {@code null}
     */
    static InjectionPlan of(Class<?> type) {
        return PLANS.get(type);
    }

    /**
     * Writes a dependency into the slot that owns the given dependency index.
     *
     * <p>Fields come first in declaration order, then single-parameter
     * {@code @Inject} setters, which is the order the container's dependency
     * array uses. An index with no slot is ignored.</p>
     *
     * @param instance the bean instance
     * @param dependencyIndex the index of the dependency in the bean's array
     * @param value the value to inject
     */
    void inject(Object instance, int dependencyIndex, Object value) {
        if (dependencyIndex >= 0 && dependencyIndex < slots.length) {
            slots[dependencyIndex].inject(instance, value);
        }
    }

    private static InjectionPlan build(Class<?> type) {
        MethodHandles.Lookup lookup = privateLookup(type);
        List<Slot> slots = new ArrayList<>();

        for (Field field : type.getDeclaredFields()) {
            if (field.isAnnotationPresent(Inject.class)) {
                slots.add(fieldSlot(lookup, type, field));
            }
        }
        for (Method method : type.getDeclaredMethods()) {
            if (method.isAnnotationPresent(Inject.class)
                    && method.getName().startsWith("set")
                    && method.getParameterCount() == 1) {
                slots.add(setterSlot(lookup, type, method));
            }
        }
        return slots.isEmpty() ? EMPTY : new InjectionPlan(slots.toArray(new Slot[0]));
    }

    private static MethodHandles.Lookup privateLookup(Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(type, MethodHandles.lookup());
        } catch (IllegalAccessException notOpen) {
            return null;
        }
    }

    private static Slot fieldSlot(MethodHandles.Lookup lookup, Class<?> type, Field field) {
        VarHandle handle = null;
        if (lookup != null) {
            try {
                handle = lookup.findVarHandle(type, field.getName(), field.getType());
            } catch (NoSuchFieldException | IllegalAccessException unavailable) {
                handle = null;
            }
        }
        if (handle == null) {
            field.setAccessible(true);
        }
        return new FieldSlot(handle, field);
    }

    private static Slot setterSlot(MethodHandles.Lookup lookup, Class<?> type, Method method) {
        MethodHandle handle = null;
        if (lookup != null) {
            try {
                handle = lookup.findVirtual(type, method.getName(),
                        MethodType.methodType(void.class, method.getParameterTypes()[0]));
            } catch (NoSuchMethodException | IllegalAccessException unavailable) {
                handle = null;
            }
        }
        if (handle == null) {
            method.setAccessible(true);
        }
        return new SetterSlot(handle, method);
    }

    private interface Slot {
        void inject(Object target, Object value);
    }

    private record FieldSlot(VarHandle handle, Field field) implements Slot {

        @Override
        public void inject(Object target, Object value) {
            // A VarHandle only widens; Field.set also unwraps into primitives, so
            // anything that is not an exact instance of the field type takes the
            // reflective path and keeps the old conversion rules.
            if (handle != null
                    && (value == null ? !field.getType().isPrimitive() : field.getType().isInstance(value))) {
                handle.set(target, value);
                return;
            }
            try {
                field.set(target, value);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to inject field " + field.getName(), e);
            }
        }
    }

    private record SetterSlot(MethodHandle handle, Method method) implements Slot {

        @Override
        public void inject(Object target, Object value) {
            if (handle != null) {
                try {
                    handle.invoke(target, value);
                    return;
                } catch (ClassCastException mismatch) {
                    // Argument does not fit the parameter type: let reflection decide.
                } catch (RuntimeException | Error runtime) {
                    throw runtime;
                } catch (Throwable checked) {
                    throw new IllegalStateException("Failed to invoke setter: " + method.getName(), checked);
                }
            }
            try {
                method.invoke(target, value);
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw new IllegalStateException("Failed to invoke setter: " + method.getName(), e);
            }
        }
    }
}
