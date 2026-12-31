package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.core.Warmup;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;

import java.net.URL;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * Opt-in profile of FXML view loading, run on the JavaFX Application Thread.
 *
 * <p>Not part of the default suite: the class name matches none of Surefire's
 * default includes, so it only runs when asked for explicitly:</p>
 *
 * <pre>{@code
 * xvfb-run -a mvn -pl warmup-javafx test -Dtest=FxLoadProfile
 * }</pre>
 *
 * <p>The point of the measurement is to know what a view load actually costs, so
 * that optimisation effort goes where the time is. It compares a plain
 * {@code FXMLLoader} with {@link FxLoader#loadView(String)} to show what the
 * dependency-injection layer adds, and a five-node view against a realistic
 * sixty-node form to show how the cost scales with the number of controls.</p>
 */
class FxLoadProfile {

    private static final String VIEW = "/io/github/yasmramos/warmup/javafx/perf-view.fxml";
    private static final int WARMUP = 50;
    private static final int ITERATIONS = 300;

    @Test
    void measure() throws Exception {
        startToolkit();
        CompletableFuture<String> report = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                report.complete(run());
            } catch (Throwable t) {
                report.completeExceptionally(t);
            }
        });
        System.out.println(report.get(120, TimeUnit.SECONDS));
    }

    private String run() throws Exception {
        Warmup warmup = Warmup.builder().registerShutdownHook(false).build();
        FxLoader fxLoader = new FxLoader(warmup, false);
        URL url = getClass().getResource(VIEW);

        StringBuilder out = new StringBuilder("\n=== FXML load timing (ns/op, %d iterations after %d warmup) ===\n"
                .formatted(ITERATIONS, WARMUP));

        long[] raw = new long[ITERATIONS];
        for (int i = 0; i < WARMUP; i++) {
            new FXMLLoader(url).load();
        }
        for (int i = 0; i < ITERATIONS; i++) {
            long start = System.nanoTime();
            new FXMLLoader(url).load();
            raw[i] = System.nanoTime() - start;
        }
        out.append(format("raw FXMLLoader.load", raw));

        long[] ctor = new long[ITERATIONS];
        for (int i = 0; i < ITERATIONS; i++) {
            long start = System.nanoTime();
            new FXMLLoader(url);
            ctor[i] = System.nanoTime() - start;
        }
        out.append(format("new FXMLLoader(url)", ctor));

        URL trivial = getClass().getResource("/io/github/yasmramos/warmup/javafx/test.fxml");
        long[] trivialSamples = new long[ITERATIONS];
        for (int i = 0; i < WARMUP; i++) {
            new FXMLLoader(trivial).load();
        }
        for (int i = 0; i < ITERATIONS; i++) {
            long start = System.nanoTime();
            new FXMLLoader(trivial).load();
            trivialSamples[i] = System.nanoTime() - start;
        }
        out.append(format("raw load (5-node view)", trivialSamples));

        long[] viaLoader = new long[ITERATIONS];
        for (int i = 0; i < WARMUP; i++) {
            fxLoader.loadView(VIEW);
        }
        for (int i = 0; i < ITERATIONS; i++) {
            long start = System.nanoTime();
            fxLoader.loadView(VIEW);
            viaLoader[i] = System.nanoTime() - start;
        }
        out.append(format("FxLoader.loadView", viaLoader));

        warmup.shutdown();
        return out.toString();
    }

    private static String format(String label, long[] samples) {
        long[] sorted = samples.clone();
        Arrays.sort(sorted);
        long sum = 0;
        for (long s : sorted) {
            sum += s;
        }
        return "%-24s p50=%,9d  p90=%,9d  p99=%,9d  mean=%,9d  max=%,9d%n".formatted(
                label,
                sorted[sorted.length / 2],
                sorted[(int) (sorted.length * 0.9)],
                sorted[(int) (sorted.length * 0.99)],
                sum / sorted.length,
                sorted[sorted.length - 1]);
    }

    private static void startToolkit() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        try {
            Platform.startup(started::countDown);
        } catch (IllegalStateException alreadyStarted) {
            started.countDown();
        }
        started.await(30, TimeUnit.SECONDS);
    }
}
