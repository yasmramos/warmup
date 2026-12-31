package io.github.yasmramos.warmup.core.container;

import io.github.yasmramos.warmup.annotations.Inject;
import io.github.yasmramos.warmup.annotations.Value;
import io.github.yasmramos.warmup.core.config.PropertyResolver;
import io.github.yasmramos.warmup.core.config.PropertySource;
import io.github.yasmramos.warmup.core.registry.BeanDefinition;
import io.github.yasmramos.warmup.core.registry.TypedValueDependency;
import io.github.yasmramos.warmup.core.registry.ValueDependency;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link ValueResolver}, the collaborator that turns a {@code @Value}
 * expression into the object a bean needs.
 */
class ValueResolverTest {

    private static ValueResolver resolverWith(Map<String, String> properties) {
        PropertyResolver properties1 = new PropertyResolver();
        properties1.addPropertySource(new MapPropertySource(properties));
        return new ValueResolver(properties1);
    }

    private static ValueDependency dependency(String expression, Class<?> targetType) {
        return new ValueDependency(expression, targetType);
    }

    @Test
    void resolve_stringTarget_returnsString() {
        ValueResolver resolver = resolverWith(Map.of("app.name", "warmup"));

        Object value = resolver.resolve(dependency("${app.name}", String.class));

        assertEquals("warmup", value);
    }

    @Test
    void resolve_primitiveTargets_convertToTheirTypes() {
        ValueResolver resolver = resolverWith(Map.of(
                "app.count", "42",
                "app.total", "9000000000",
                "app.enabled", "true",
                "app.ratio", "1.5"));

        assertEquals(42, resolver.resolve(dependency("${app.count}", int.class)));
        assertEquals(42, resolver.resolve(dependency("${app.count}", Integer.class)));
        assertEquals(9000000000L, resolver.resolve(dependency("${app.total}", long.class)));
        assertEquals(true, resolver.resolve(dependency("${app.enabled}", boolean.class)));
        assertEquals(1.5, resolver.resolve(dependency("${app.ratio}", double.class)));
    }

    @Test
    void resolve_enumTarget_returnsConstant() {
        ValueResolver resolver = resolverWith(Map.of("app.mode", "PRODUCTION"));

        Object value = resolver.resolve(dependency("${app.mode}", Mode.class));

        assertEquals(Mode.PRODUCTION, value);
    }

    @Test
    void resolve_unknownTarget_fallsBackToString() {
        ValueResolver resolver = resolverWith(Map.of("app.id", "abc"));

        Object value = resolver.resolve(dependency("${app.id}", StringBuilder.class));

        assertEquals("abc", value);
    }

    @Test
    void resolve_collectionTarget_splitsTrimsAndDropsBlanks() {
        ValueResolver resolver = resolverWith(Map.of("app.ports", " 8080 , 8081 ,, "));

        Object value = resolver.resolve(dependency("${app.ports}", List.class));

        assertEquals(List.of("8080", "8081"), value);
    }

    @Test
    void resolve_collectionTarget_honoursDeclaredRawType() {
        ValueResolver resolver = resolverWith(Map.of("app.tags", "a,b"));

        Object value = resolver.resolve(dependency("${app.tags}", Set.class));

        assertInstanceOf(Set.class, value);
        assertEquals(Set.of("a", "b"), value);
    }

    @Test
    void resolve_blankCollectionValue_returnsEmptyCollection() {
        ValueResolver resolver = resolverWith(Map.of("app.tags", "  "));

        Object value = resolver.resolve(dependency("${app.tags}", List.class));

        assertEquals(List.of(), value);
    }

    @Test
    void resolveTyped_integerElements_convertsEachElement() {
        ValueResolver resolver = resolverWith(Map.of("app.ports", "8080, 8081"));
        String marker = TypedValueDependency.marker(List.class.getName(), Integer.class.getName(), "${app.ports}");

        Object value = resolver.resolveTyped(marker);

        assertEquals(List.of(8080, 8081), value);
    }

    @Test
    void resolveTyped_decimalElements_convertsToBigDecimal() {
        ValueResolver resolver = resolverWith(Map.of("app.prices", "1.50,2.75"));
        String marker = TypedValueDependency.marker(List.class.getName(), BigDecimal.class.getName(), "${app.prices}");

        Object value = resolver.resolveTyped(marker);

        assertEquals(List.of(new BigDecimal("1.50"), new BigDecimal("2.75")), value);
    }

    @Test
    void resolveTyped_declaredTypeIsNotACollection_returnsRawString() {
        ValueResolver resolver = resolverWith(Map.of("app.ports", "8080,8081"));
        String marker = TypedValueDependency.marker(String.class.getName(), String.class.getName(), "${app.ports}");

        Object value = resolver.resolveTyped(marker);

        assertEquals("8080,8081", value);
    }

    @Test
    void requireConfigured_withoutPropertyResolver_namesTheBean() {
        ValueResolver resolver = new ValueResolver(null);

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> resolver.requireConfigured("orders"));

        assertTrue(failure.getMessage().contains("'orders'"), failure.getMessage());
        assertTrue(failure.getMessage().contains("propertySource"), failure.getMessage());
    }

    @Test
    void requireConfigured_withPropertyResolver_doesNothing() {
        resolverWith(Map.of()).requireConfigured("orders");
    }

    @Test
    void targetType_constructorParameter_wins() {
        ValueResolver resolver = resolverWith(Map.of());

        assertEquals(List.class, resolver.targetType(definitionOf(ConstructorBean.class), 0));
        assertEquals(String.class, resolver.targetType(definitionOf(ConstructorBean.class), 1));
    }

    @Test
    void targetType_valueAndInjectFields_followConstructorParameters() {
        ValueResolver resolver = resolverWith(Map.of());

        // No constructor takes arguments, so index 0 is the first annotated field.
        assertEquals(int.class, resolver.targetType(definitionOf(FieldBean.class), 0));
        assertEquals(Set.class, resolver.targetType(definitionOf(FieldBean.class), 1));
    }

    @Test
    void targetType_setterParameter_afterFields() {
        ValueResolver resolver = resolverWith(Map.of());

        assertEquals(long.class, resolver.targetType(definitionOf(SetterBean.class), 1));
    }

    @Test
    void targetType_unmappableIndex_returnsString() {
        ValueResolver resolver = resolverWith(Map.of());

        assertEquals(String.class, resolver.targetType(definitionOf(FieldBean.class), 99));
    }

    @Test
    void targetType_withoutPropertyResolver_isStillComputed() {
        ValueResolver resolver = new ValueResolver(null);

        assertEquals(List.class, resolver.targetType(definitionOf(ConstructorBean.class), 0));
    }

    @Test
    void resolve_missingProperty_failsLoudlyInsteadOfInjectingNull() {
        ValueResolver resolver = resolverWith(Map.of());

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> resolver.resolve(dependency("${missing.key}", String.class)));

        assertTrue(failure.getMessage().contains("missing.key"), failure.getMessage());
    }

    private static BeanDefinition<?> definitionOf(Class<?> type) {
        return new BeanDefinition<>(type, type.getSimpleName());
    }

    enum Mode {
        DEVELOPMENT,
        PRODUCTION
    }

    static class ConstructorBean {
        ConstructorBean(List<String> hosts, String name) {
        }
    }

    static class FieldBean {
        @Value("${app.count}")
        int count;

        @Inject
        Set<String> tags;
    }

    static class SetterBean {
        @Value("${app.name}")
        String name;

        @Inject
        void setTimeout(long timeout) {
        }
    }

    private static final class MapPropertySource implements PropertySource {

        private final Map<String, String> values;

        private MapPropertySource(Map<String, String> values) {
            this.values = values;
        }

        @Override
        public String getProperty(String key) {
            return values.get(key);
        }

        @Override
        public boolean contains(String key) {
            return values.containsKey(key);
        }

        @Override
        public String getName() {
            return "test-map";
        }
    }
}
