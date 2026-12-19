// SPDX-License-Identifier: Apache-2.0
package com.guicedee.faulttolerance.test;

import com.google.inject.AbstractModule;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.matcher.Matchers;
import com.guicedee.faulttolerance.implementations.FallbackInterceptor;
import org.eclipse.microprofile.faulttolerance.ExecutionContext;
import org.eclipse.microprofile.faulttolerance.Fallback;
import org.eclipse.microprofile.faulttolerance.FallbackHandler;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class FallbackInterceptorTest {
    private final Injector injector = Guice.createInjector(new AbstractModule() {
        @Override
        protected void configure() {
            bindInterceptor(Matchers.any(), Matchers.any(), new FallbackInterceptor());
        }
    });

    @Test
    void preservesSuccessAndPrefersTheFallbackWithMatchingParameters() {
        Service service = injector.getInstance(Service.class);

        assertEquals("primary", service.call("primary", false));
        assertEquals("recovered input", service.call("input", true));
    }

    @Test
    void usesTheNoArgumentFallbackWhenTheParametersDoNotMatch() {
        Service service = injector.getInstance(Service.class);

        assertEquals("no arguments", service.callWithoutMatchingParameters(new IllegalArgumentException("original")));
    }

    @Test
    void handlerReceivesInvocationContext() throws Exception {
        Service service = injector.getInstance(Service.class);
        var original = new IllegalArgumentException("original");

        ExecutionContext context = service.withHandler("input", original);

        assertEquals(Service.class.getMethod("withHandler", String.class, RuntimeException.class),
                context.getMethod());
        assertArrayEquals(new Object[]{"input", original}, context.getParameters());
        assertSame(original, context.getFailure());
    }

    @Test
    void defaultFallbackRethrowsTheOriginalFailure() {
        Service service = injector.getInstance(Service.class);
        var original = new IllegalArgumentException("original");

        assertSame(original, assertThrows(IllegalArgumentException.class, () -> service.withoutRecovery(original)));
    }

    @Test
    void reportsMissingMethodAndInaccessibleHandlerConstructor() {
        Service service = injector.getInstance(Service.class);
        var original = new IllegalArgumentException("original");

        var missingMethod = assertThrows(IllegalStateException.class, () -> service.withMissingMethod(original));
        assertInstanceOf(NoSuchMethodException.class, missingMethod.getCause());
        assertTrue(missingMethod.getMessage().contains("missingRecovery"));

        var inaccessibleHandler = assertThrows(IllegalStateException.class, () -> service.withPrivateHandler(original));
        assertInstanceOf(IllegalAccessException.class, inaccessibleHandler.getCause());
        assertTrue(inaccessibleHandler.getMessage().contains(PrivateConstructorHandler.class.getName()));
    }

    public static class Service {
        @Fallback(fallbackMethod = "recover")
        public String call(String input, boolean fail) {
            if (fail) {
                throw new IllegalArgumentException(input);
            }
            return input;
        }

        public String recover(String input, boolean fail) {
            return "recovered " + input;
        }

        public String recover() {
            return "no arguments";
        }

        @Fallback(fallbackMethod = "recover")
        public String callWithoutMatchingParameters(RuntimeException failure) {
            throw failure;
        }

        @Fallback(ContextHandler.class)
        public ExecutionContext withHandler(String input, RuntimeException failure) {
            throw failure;
        }

        @Fallback
        public String withoutRecovery(RuntimeException failure) {
            throw failure;
        }

        @Fallback(fallbackMethod = "missingRecovery")
        public String withMissingMethod(RuntimeException failure) {
            throw failure;
        }

        @Fallback(PrivateConstructorHandler.class)
        public String withPrivateHandler(RuntimeException failure) {
            throw failure;
        }
    }

    public static class ContextHandler implements FallbackHandler<ExecutionContext> {
        @Override
        public ExecutionContext handle(ExecutionContext context) {
            return context;
        }
    }

    public static class PrivateConstructorHandler implements FallbackHandler<String> {
        private PrivateConstructorHandler() {
        }

        @Override
        public String handle(ExecutionContext context) {
            throw new AssertionError("Handler construction should have failed");
        }
    }
}
