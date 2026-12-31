package io.github.yasmramos.warmup.core.container;

import io.github.yasmramos.warmup.annotations.Inject;
import io.github.yasmramos.warmup.annotations.Value;
import io.github.yasmramos.warmup.core.config.PropertyResolver;
import io.github.yasmramos.warmup.core.registry.BeanDefinition;
import io.github.yasmramos.warmup.core.registry.CollectionDependency;
import io.github.yasmramos.warmup.core.registry.TypedValueDependency;
import io.github.yasmramos.warmup.core.registry.ValueDependency;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collection;

/**
 * Turns a {@code @Value} expression into the object a bean actually needs.
 *
 * <p>The annotation processor emits the expression as a marker; resolving it is
 * three steps that always travel together and are easy to get wrong apart:
 * read the placeholder through the {@link PropertyResolver}, decide whether the
 * declared type wants a collection or a scalar, and convert each element to the
 * declared element type.</p>
 *
 * <p>This class owns all three. It is package-private on purpose: the container
 * is its only caller, and keeping it out of the public surface lets the
 * conversion rules change without a breaking-change review. {@code Container}
 * used to carry these ~180 lines inline.</p>
 *
 * @since 1.0.0
 */
final class ValueResolver {

    private final PropertyResolver properties;

    /**
     * Creates a resolver backed by the given property source.
     *
     * @param properties the property resolver, or {@code null} when the
     * container was built without one
     */
    ValueResolver(PropertyResolver properties) {
        this.properties = properties;
    }

    /**
     * Fails with the message a user needs when a bean asks for a
     * {@code @Value} but no property source was configured.
     *
     * <p>Both injection paths call this before resolving, so the wording lives
     * in one place instead of being copied into every branch that can hit a
     * configuration dependency.</p>
     *
     * @param beanName the bean that declares the configuration dependency
     * @throws IllegalStateException when no {@link PropertyResolver} is available
     */
    void requireConfigured(String beanName) {
        if (properties == null) {
            throw new IllegalStateException(
                    "PropertyResolver not configured but @Value dependency found in bean '"
                    + beanName + "'. Use Warmup.builder().propertySource(...) to configure."
            );
        }
    }

    /**
     * Resolves a scalar or string-to-collection {@code @Value} dependency.
     *
     * <p>Collection targets are split on commas and each element is converted to
     * {@link String}: a plain {@code @Value} carries no element type, so the
     * typed variant goes through {@link #resolveTyped(String)} instead.</p>
     *
     * @param dependency the expression and the declared target type
     * @return the resolved value, converted to the target type
     */
    Object resolve(ValueDependency dependency) {
        String expression = dependency.expression();
        Class<?> targetType = dependency.targetType();

        CollectionDependency.Kind kind = CollectionDependency.kindOfType(targetType);
        if (kind != null) {
            return splitIntoCollection(targetType, kind, properties.resolveString(expression), String.class);
        }

        if (targetType == String.class) {
            return properties.resolveString(expression);
        } else if (targetType == int.class || targetType == Integer.class) {
            return properties.resolveInt(expression);
        } else if (targetType == long.class || targetType == Long.class) {
            return properties.resolveLong(expression);
        } else if (targetType == boolean.class || targetType == Boolean.class) {
            return properties.resolveBoolean(expression);
        } else if (targetType == double.class || targetType == Double.class) {
            return properties.resolveDouble(expression);
        } else if (targetType.isEnum()) {
            return properties.resolveEnum(expression, asEnumType(targetType));
        }
        return properties.resolveString(expression);
    }

    /**
     * Resolves a typed {@code @Value} collection dependency encoded as a
     * {@link TypedValueDependency} marker.
     *
     * <p>Reads the declared raw collection type and element type back out of the
     * marker, resolves the expression, and splits the result into a collection
     * of converted elements, so {@code @Value("${app.ports}") List<Integer>}
     * yields integers and not strings.</p>
     *
     * @param marker the dependency name produced by the annotation processor
     * @return a mutable collection of the declared type with converted elements,
     * or the raw string when the declared type is not a supported collection
     */
    Object resolveTyped(String marker) {
        Class<?> declaredType = TypedValueDependency.loadType(TypedValueDependency.declaredTypeOf(marker));
        Class<?> elementType = TypedValueDependency.loadType(TypedValueDependency.elementOf(marker));
        CollectionDependency.Kind kind = CollectionDependency.kindOfType(declaredType);
        String raw = properties.resolveString(TypedValueDependency.expressionOf(marker));
        if (kind == null) {
            return raw;
        }
        return splitIntoCollection(declaredType, kind, raw, elementType);
    }

    /**
     * Best-effort target type for a {@code @Value} dependency at the given
     * dependency index.
     *
     * <p>Constructor parameters come first in the dependency array, followed by
     * {@code @Inject} / {@code @Value} fields and single-argument
     * {@code @Inject} setters. Only the erased type is needed, because it drives
     * string-to-collection conversion ({@code List} versus {@code String}).</p>
     *
     * @param definition the owning bean definition
     * @param dependencyIndex the dependency index
     * @return the erased injection type driving value conversion, or
     * {@link String} when the index cannot be mapped
     */
    Class<?> targetType(BeanDefinition<?> definition, int dependencyIndex) {
        Class<?> beanType = definition.type();

        for (Constructor<?> constructor : beanType.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (dependencyIndex < parameters.length) {
                return parameters[dependencyIndex];
            }
        }

        int index = 0;
        for (Field field : beanType.getDeclaredFields()) {
            if (field.isAnnotationPresent(Inject.class) || field.isAnnotationPresent(Value.class)) {
                if (index == dependencyIndex) {
                    return field.getType();
                }
                index++;
            }
        }
        for (Method method : beanType.getDeclaredMethods()) {
            if (method.isAnnotationPresent(Inject.class) && method.getParameterCount() == 1) {
                if (index == dependencyIndex) {
                    return method.getParameterTypes()[0];
                }
                index++;
            }
        }
        return String.class;
    }

    /**
     * Splits a comma separated configuration value into the declared collection
     * type.
     *
     * <p>For example {@code @Value("${app.ports}") List<String>} with
     * {@code app.ports = "8080, 8081"} yields {@code ["8080", "8081"]}. The
     * declared raw type is honoured ({@code LinkedList}, {@code TreeSet},
     * {@code Deque}, ...) and blank entries are dropped.</p>
     *
     * @param targetType the declared raw collection type
     * @param kind the collection kind
     * @param raw the resolved property value
     * @param elementType the element type to convert each split value to
     * @return a mutable collection of the declared type
     */
    @SuppressWarnings("unchecked")
    private Object splitIntoCollection(Class<?> targetType, CollectionDependency.Kind kind,
            String raw, Class<?> elementType) {
        Object container = CollectionDependency.newContainer(targetType, kind);
        if (raw != null && !raw.isBlank()) {
            for (String part : raw.split(",", -1)) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    ((Collection<Object>) container).add(convertElement(trimmed, elementType));
                }
            }
        }
        return container;
    }

    /**
     * Converts a single configuration value to the requested element type.
     *
     * <p>Supports {@code String}, the eight boxed primitives, {@code BigInteger},
     * {@code BigDecimal} and enums. Unknown types fall back to the raw
     * string.</p>
     *
     * @param value the trimmed configuration value
     * @param elementType the requested element type
     * @return the converted value
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object convertElement(String value, Class<?> elementType) {
        if (elementType == null || elementType == String.class || elementType == Object.class) {
            return value;
        }
        if (elementType == Integer.class || elementType == int.class) {
            return Integer.valueOf(value);
        }
        if (elementType == Long.class || elementType == long.class) {
            return Long.valueOf(value);
        }
        if (elementType == Boolean.class || elementType == boolean.class) {
            return Boolean.valueOf(value);
        }
        if (elementType == Double.class || elementType == double.class) {
            return Double.valueOf(value);
        }
        if (elementType == Float.class || elementType == float.class) {
            return Float.valueOf(value);
        }
        if (elementType == Short.class || elementType == short.class) {
            return Short.valueOf(value);
        }
        if (elementType == Byte.class || elementType == byte.class) {
            return Byte.valueOf(value);
        }
        if (elementType == Character.class || elementType == char.class) {
            return value.isEmpty() ? null : value.charAt(0);
        }
        if (elementType == BigInteger.class) {
            return new BigInteger(value);
        }
        if (elementType == BigDecimal.class) {
            return new BigDecimal(value);
        }
        if (elementType.isEnum()) {
            return Enum.valueOf((Class<? extends Enum>) elementType, value);
        }
        return value;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Class<Enum> asEnumType(Class<?> type) {
        return (Class<Enum>) type;
    }
}
