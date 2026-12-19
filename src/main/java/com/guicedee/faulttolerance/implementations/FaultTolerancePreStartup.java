// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.implementations;

import com.guicedee.client.utils.Discovery;
import com.guicedee.client.services.lifecycle.IGuicePreStartup;
import com.guicedee.client.services.lifecycle.IGuicePreDestroy;
import com.guicedee.faulttolerance.FaultToleranceOptions;
import io.vertx.core.Future;

import java.util.List;

/**
 * Pre-startup hook that discovers {@link FaultToleranceOptions} from the classpath
 * and makes the resolved options available to other fault tolerance components.
 *
 * <p>This hook runs early in the Guiced lifecycle (sortOrder = MIN_VALUE + 45)
 * to ensure fault tolerance configuration is available before the Guice injector is created.</p>
 */
public class FaultTolerancePreStartup implements IGuicePreStartup<FaultTolerancePreStartup>,
        IGuicePreDestroy<FaultTolerancePreStartup> {

    private static volatile FaultToleranceOptions options;

    @Override
    public void onDestroy() {
        CircuitBreakerInterceptor.resetAll();
        BulkheadInterceptor.resetAll();
        TimeoutInterceptor.shutdownExecutor();
        AsynchronousInterceptor.shutdownExecutor();
        setOptions(null);
    }

    private static void setOptions(FaultToleranceOptions resolved) {
        options = resolved;
    }

    /**
     * Scans for {@link FaultToleranceOptions} annotations and initializes the configuration.
     *
     * @return a list of futures representing startup completion
     */
    @Override
    public List<Future<Boolean>> onStartup() {
        var annotations = Discovery.annotations(FaultToleranceOptions.class);
        if (!annotations.isEmpty()) {
            FaultToleranceOptions annotation = annotations.getFirst();
            setOptions(new FaultToleranceOptions() {
                @Override
                public Class<? extends java.lang.annotation.Annotation> annotationType() {
                    return FaultToleranceOptions.class;
                }

                @Override
                public boolean enabled() {
                    return Boolean.parseBoolean(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "FT_ENABLED", String.valueOf(annotation.enabled())));
                }

                @Override
                public int retryMaxRetries() {
                    return Integer.parseInt(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "FT_RETRY_MAX_RETRIES", String.valueOf(annotation.retryMaxRetries())));
                }

                @Override
                public long timeoutValue() {
                    return Long.parseLong(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "FT_TIMEOUT_VALUE", String.valueOf(annotation.timeoutValue())));
                }

                @Override
                public double circuitBreakerFailureRatio() {
                    return Double.parseDouble(com.guicedee.client.Environment.getSystemPropertyOrEnvironment(
                            "FT_CIRCUIT_BREAKER_FAILURE_RATIO",
                            String.valueOf(annotation.circuitBreakerFailureRatio())));
                }
            });
        }
        return List.of(Future.succeededFuture(true));
    }

    /**
     * Returns the resolved {@link FaultToleranceOptions}, or {@code null} if none was found.
     *
     * @return the options, or null
     */
    public static FaultToleranceOptions getOptions() {
        return options;
    }

    /**
     * Returns whether fault tolerance is enabled.
     *
     * <p>Checks the resolved options first, then falls back to the {@code FT_ENABLED} environment variable,
     * and finally defaults to {@code true}.</p>
     *
     * @return true if fault tolerance is enabled
     */
    public static boolean isEnabled() {
        FaultToleranceOptions resolved = getOptions();
        if (resolved != null) {
            return resolved.enabled();
        }
        return Boolean.parseBoolean(
                com.guicedee.client.Environment.getSystemPropertyOrEnvironment("FT_ENABLED", "true"));
    }

    /**
     * Returns the sort order for this pre-startup hook.
     *
     * @return the sort order value
     */
    @Override
    public Integer sortOrder() {
        return Integer.MIN_VALUE + 45;
    }
}
