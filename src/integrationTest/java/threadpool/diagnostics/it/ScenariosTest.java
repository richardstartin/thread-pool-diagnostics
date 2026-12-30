package threadpool.diagnostics.it;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ScenariosTest {

    private static void verify(Scenarios.Outcome outcome) {
        System.out.println(outcome.describe());
        assertTrue(outcome.ok(), outcome::describe);
    }

    @Test
    void cpuBound() {
        verify(Scenarios.cpuBound());
    }

    @Test
    void blockingNeedsThreads() {
        verify(Scenarios.blockingNeedsThreads());
    }

    @Test
    void blockingNeedsVirtualThreads() {
        verify(Scenarios.blockingNeedsVirtualThreads());
    }

    @Test
    void cpuShortfall() {
        verify(Scenarios.cpuShortfall());
    }

    @Test
    void heterogeneous() {
        verify(Scenarios.heterogeneous());
    }

    @Test
    void shortTasksAreSampled() {
        verify(Scenarios.shortTasksAreSampled());
    }
}
