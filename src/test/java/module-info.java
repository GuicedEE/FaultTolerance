// SPDX-License-Identifier: Apache-2.0
open module guiced.faulttolerance.test {
    requires transitive com.guicedee.faulttolerance;
    requires org.junit.jupiter.api;
    requires transitive com.guicedee.modules.services.faulttolerance;

    exports com.guicedee.faulttolerance.test;

    provides com.guicedee.client.services.IGuiceDiscovery with
            com.guicedee.faulttolerance.test.FaultToleranceIntegrationTest.Fixture;
}
