package io.github.yasmramos.warmup.javafx.api;

import io.github.yasmramos.warmup.core.annotation.Internal;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Guards the frozen public API.
 *
 * <p>Warmup 1.0.0 promises that its public surface does not change without a
 * deliberate decision. This test makes the promise mechanical: it renders every
 * public type, constructor, method and field of a module into sorted lines,
 * compares them with a checked-in snapshot, and fails on any difference.</p>
 *
 * <p>Types marked {@link Internal} are excluded on purpose: they may change at
 * will, which is the point of the annotation.</p>
 *
 * <p>When a change is intended, regenerate the snapshot with</p>
 * <pre>{@code
 * mvn -pl warmup-javafx test -Dtest=PublicApiSurfaceTest -Dwarmup.api.update=true
 * }</pre>
 * <p>and commit the resulting file. The diff in that commit is the API change,
 * which is exactly what a reviewer needs to see.</p>
 */
class PublicApiSurfaceTest {

    private static final String UPDATE_PROPERTY = "warmup.api.update";

    @Test
    void javafxApiMatchesTheSnapshot() throws Exception {
        assertMatchesSnapshot("warmup-javafx", "io.github.yasmramos.warmup.javafx");
    }

    private static void assertMatchesSnapshot(String module, String rootPackage) throws Exception {
        Set<String> actual = renderPublicSurface(Path.of("target", "classes"), rootPackage);
        Path snapshot = Path.of("src", "test", "resources", "api", module + ".api");

        if (Boolean.getBoolean(UPDATE_PROPERTY)) {
            Files.createDirectories(snapshot.getParent());
            Files.write(snapshot, actual);
            return;
        }

        assertTrue(Files.exists(snapshot),
                "Missing API snapshot " + snapshot + "; generate it with -D" + UPDATE_PROPERTY + "=true");

        Set<String> expected = new TreeSet<>(Files.readAllLines(snapshot));

        Set<String> added = new TreeSet<>(actual);
        added.removeAll(expected);
        Set<String> removed = new TreeSet<>(expected);
        removed.removeAll(actual);

        if (!added.isEmpty() || !removed.isEmpty()) {
            fail("The public API changed.\n\nAdded (check that each one is intended):\n"
                    + String.join("\n", added)
                    + "\n\nRemoved (this breaks clients):\n"
                    + String.join("\n", removed)
                    + "\n\nIf the change is intended, regenerate the snapshot with -D"
                    + UPDATE_PROPERTY + "=true and commit it.");
        }
    }

    private static Set<String> renderPublicSurface(Path classesDir, String rootPackage) throws IOException {
        assertTrue(Files.isDirectory(classesDir), "Compiled classes not found at " + classesDir + "; run mvn test");

        Set<String> lines = new TreeSet<>();
        List<Path> classFiles;
        try (Stream<Path> files = Files.walk(classesDir)) {
            classFiles = files.filter(path -> path.toString().endsWith(".class")).toList();
        }

        ClassLoader loader = PublicApiSurfaceTest.class.getClassLoader();
        for (Path file : classFiles) {
            String name = className(classesDir, file);
            if (!name.startsWith(rootPackage)) {
                continue;
            }
            Class<?> type = load(loader, name);
            if (isApi(type)) {
                renderType(type, lines);
            }
        }
        return lines;
    }

    private static Class<?> load(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            throw new IllegalStateException("Cannot load " + name
                    + "; the API snapshot needs every class in the module to be loadable", e);
        }
    }

    private static String className(Path classesDir, Path file) {
        String relative = classesDir.relativize(file).toString();
        return relative.substring(0, relative.length() - ".class".length())
                .replace(java.io.File.separatorChar, '.');
    }

    private static boolean isApi(Class<?> type) {
        if (!Modifier.isPublic(type.getModifiers())) {
            return false;
        }
        if (type.isSynthetic() || type.isAnonymousClass() || type.isLocalClass()) {
            return false;
        }
        return !type.isAnnotationPresent(Internal.class);
    }

    private static void renderType(Class<?> type, Set<String> lines) {
        String name = type.getName();
        lines.add("T " + name + " " + kind(type) + " " + Modifier.toString(type.getModifiers()));

        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            if (Modifier.isPublic(constructor.getModifiers()) && !constructor.isSynthetic()
                    && !constructor.isAnnotationPresent(Internal.class)) {
                lines.add("C " + name + "(" + parameters(constructor.getParameterTypes()) + ") "
                        + Modifier.toString(constructor.getModifiers()));
            }
        }

        for (Method method : type.getDeclaredMethods()) {
            if (Modifier.isPublic(method.getModifiers()) && !method.isSynthetic() && !method.isBridge()
                    && !method.isAnnotationPresent(Internal.class)) {
                lines.add("M " + name + "#" + method.getName() + "(" + parameters(method.getParameterTypes()) + ") "
                        + method.getReturnType().getTypeName() + " " + Modifier.toString(method.getModifiers()));
            }
        }

        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isPublic(field.getModifiers()) && !field.isSynthetic()
                    && !field.isAnnotationPresent(Internal.class)) {
                lines.add("F " + name + "#" + field.getName() + " " + field.getType().getTypeName()
                        + " " + Modifier.toString(field.getModifiers()));
            }
        }
    }

    private static String kind(Class<?> type) {
        if (type.isAnnotation()) {
            return "annotation";
        }
        if (type.isEnum()) {
            return "enum";
        }
        if (type.isRecord()) {
            return "record";
        }
        if (type.isInterface()) {
            return "interface";
        }
        return "class";
    }

    private static String parameters(Class<?>[] types) {
        return Stream.of(types)
                .map(Class::getTypeName)
                .collect(Collectors.joining(", "));
    }
}
