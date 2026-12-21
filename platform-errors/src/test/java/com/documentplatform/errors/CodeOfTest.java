package com.documentplatform.errors;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The code a failure carries, found anywhere in its cause chain and never from its message. */
class CodeOfTest {

    private static final PlatformCode CODE = ErrorsTest.SampleCode.SAMPLE_REFUSED;

    static final class Coded extends RuntimeException implements HasPlatformCode {
        private final PlatformCode code;

        Coded(PlatformCode code, Throwable cause) {
            super("text that is never read: SAMPLE_DISK_FULL", cause);
            this.code = code;
        }

        @Override
        public PlatformCode platformCode() {
            return code;
        }
    }

    @Test
    void theFirstCodeInTheCauseChainIsFound() {
        Throwable wrapped = new IllegalStateException("outer", new RuntimeException("middle", new Coded(CODE, null)));
        assertEquals(Optional.of(CODE), HasPlatformCode.codeOf(wrapped));
        assertEquals(Optional.of(CODE), HasPlatformCode.codeOf(new Coded(CODE,
                new Coded(ErrorsTest.SampleCode.SAMPLE_DISK_FULL, null))), "the outermost code wins");
    }

    @Test
    void aCarrierWithoutACodeIsPassedOver() {
        assertEquals(Optional.of(CODE), HasPlatformCode.codeOf(new Coded(null, new Coded(CODE, null))));
    }

    @Test
    void noCodeIsEmptyAndTheMessageIsNeverRead() {
        assertEquals(Optional.empty(), HasPlatformCode.codeOf(null));
        assertEquals(Optional.empty(), HasPlatformCode.codeOf(new IllegalStateException("SAMPLE_REFUSED")));
    }

    @Test
    void aCauseChainThatLoopsEnds() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertEquals(Optional.empty(), HasPlatformCode.codeOf(a));
    }

    @Test
    void theSearchStopsAtSixteenLevels() {
        Throwable deep = new Coded(CODE, null);
        for (int i = 0; i < 15; i++) deep = new RuntimeException(deep);
        assertEquals(Optional.of(CODE), HasPlatformCode.codeOf(deep), "the 16th level is read");
        assertEquals(Optional.empty(), HasPlatformCode.codeOf(new RuntimeException(deep)), "the 17th is not");
    }
}
