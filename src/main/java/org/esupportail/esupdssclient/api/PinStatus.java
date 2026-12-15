package org.esupportail.esupdssclient.api;

/** State reported by the signing device, never inferred from local failures. */
public class PinStatus {
    public enum State { UNKNOWN, COUNT_LOW, FINAL_TRY, LOCKED }

    private final Integer remaining;
    private final State state;

    public PinStatus(Integer remaining, State state) {
        this.remaining = remaining;
        this.state = state;
    }

    public Integer getRemaining() {
        return remaining;
    }

    public State getState() {
        return state;
    }
}
