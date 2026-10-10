package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class JobsMoneyConverterTest {
    @Test
    void roundsJobsFloatNoiseToScale2() {
        assertEquals(303L, JobsMoneyConverter.toMinorHalfEven(3.0300000000000002d, 2));
        assertEquals(101L, JobsMoneyConverter.toMinorHalfEven(1.01d, 2));
        assertEquals(404L, JobsMoneyConverter.toMinorHalfEven(4.04d, 2));
    }

    @Test
    void nonPositiveBecomesZero() {
        assertEquals(0L, JobsMoneyConverter.toMinorHalfEven(0.0d, 2));
        assertEquals(0L, JobsMoneyConverter.toMinorHalfEven(-1.0d, 2));
        assertEquals(0L, JobsMoneyConverter.toMinorHalfEven(Double.NaN, 2));
        assertEquals(0L, JobsMoneyConverter.toMinorHalfEven(0.001d, 2));
    }
}
