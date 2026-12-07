package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.annotations.PreDestroy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScopedBeanStoreTest {

    @Test
    void getCachesByBeanName() {
        ScopedBeanStore store = new ScopedBeanStore();

        Object first = store.get("first", Object::new);
        Object second = store.get("second", Object::new);

        assertSame(first, store.get("first", () -> {
            throw new AssertionError("cached bean must not be recreated");
        }));
        assertNotSame(first, second);
    }

    @Test
    void getAfterCloseThrows() {
        ScopedBeanStore store = new ScopedBeanStore();
        store.close();

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> store.get("bean", Object::new));
        assertTrue(error.getMessage().contains("already been closed"), error.getMessage());
    }

    @Test
    void nullFactoryResultIsRejected() {
        ScopedBeanStore store = new ScopedBeanStore();

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> store.get("nullBean", () -> null));
        assertTrue(error.getMessage().contains("returned null"), error.getMessage());
        assertTrue(store.isEmpty(), "a failed creation must not be cached");
    }

    @Test
    void removeForcesRecreation() {
        ScopedBeanStore store = new ScopedBeanStore();

        Object first = store.get("bean", Object::new);
        store.remove("bean");
        Object second = store.get("bean", Object::new);

        assertNotSame(first, second);
    }

    @Test
    void isEmptyReflectsStoredBeans() {
        ScopedBeanStore store = new ScopedBeanStore();
        assertTrue(store.isEmpty());

        store.get("bean", Object::new);
        assertFalse(store.isEmpty());

        store.remove("bean");
        assertTrue(store.isEmpty());
    }

    @Test
    void closeDestroysBeansInReverseCreationOrder() {
        ScopedBeanStore store = new ScopedBeanStore();
        List<String> destroyed = new ArrayList<>();

        store.get("first", () -> new CloseableBean("first", destroyed));
        store.get("second", () -> new CloseableBean("second", destroyed));

        store.close();

        assertEquals(List.of("second", "first"), destroyed);
    }

    @Test
    void closeInvokesPreDestroyInsteadOfAutoCloseable() {
        ScopedBeanStore store = new ScopedBeanStore();
        List<String> events = new ArrayList<>();

        store.get("both", () -> new PreDestroyAndCloseable(events));
        store.close();

        assertEquals(List.of("preDestroy"), events);
    }

    @Test
    void closeOverriddenPreDestroyInvokesMostDerivedMethodOnce() {
        ScopedBeanStore store = new ScopedBeanStore();
        List<String> events = new ArrayList<>();

        store.get("child", () -> new ChildWithPreDestroy(events));
        store.close();

        assertEquals(List.of("child"), events);
    }

    @Test
    void closeInheritedPreDestroyStillRuns() {
        ScopedBeanStore store = new ScopedBeanStore();
        List<String> events = new ArrayList<>();

        store.get("child", () -> new ChildWithoutOverride(events));
        store.close();

        assertEquals(List.of("parent"), events);
    }

    @Test
    void closeIgnoresStaticPreDestroyMethods() {
        ScopedBeanStore store = new ScopedBeanStore();
        StaticPreDestroyBean.CALLS = 0;

        store.get("static", StaticPreDestroyBean::new);
        store.close();

        assertEquals(0, StaticPreDestroyBean.CALLS);
    }

    @Test
    void closeIsIdempotent() {
        ScopedBeanStore store = new ScopedBeanStore();
        CloseableBean[] bean = new CloseableBean[1];

        store.get("bean", () -> bean[0] = new CloseableBean("bean", new ArrayList<>()));
        store.close();
        store.close();

        assertEquals(1, bean[0].closeCalls);
    }

    @Test
    void nestedGetOnTheSameThreadIsReentrant() {
        ScopedBeanStore store = new ScopedBeanStore();

        Object outer = store.get("outer", () -> store.get("inner", Object::new));

        assertSame(outer, store.get("inner", () -> {
            throw new AssertionError("inner bean must already be cached");
        }));
    }

    private static final class CloseableBean implements AutoCloseable {

        private final String name;
        private final List<String> destroyed;
        private int closeCalls;

        private CloseableBean(String name, List<String> destroyed) {
            this.name = name;
            this.destroyed = destroyed;
        }

        @Override
        public void close() {
            closeCalls++;
            destroyed.add(name);
        }
    }

    private static final class PreDestroyAndCloseable implements AutoCloseable {

        private final List<String> events;

        private PreDestroyAndCloseable(List<String> events) {
            this.events = events;
        }

        @PreDestroy
        void destroy() {
            events.add("preDestroy");
        }

        @Override
        public void close() {
            events.add("autoCloseable");
        }
    }

    private static class ParentWithPreDestroy {

        final List<String> events;

        ParentWithPreDestroy(List<String> events) {
            this.events = events;
        }

        @PreDestroy
        void destroy() {
            events.add("parent");
        }
    }

    private static final class ChildWithPreDestroy extends ParentWithPreDestroy {

        private ChildWithPreDestroy(List<String> events) {
            super(events);
        }

        @Override
        @PreDestroy
        void destroy() {
            events.add("child");
        }
    }

    private static final class ChildWithoutOverride extends ParentWithPreDestroy {

        private ChildWithoutOverride(List<String> events) {
            super(events);
        }
    }

    private static final class StaticPreDestroyBean {

        static int CALLS;

        @PreDestroy
        static void destroy() {
            CALLS++;
        }
    }
}
