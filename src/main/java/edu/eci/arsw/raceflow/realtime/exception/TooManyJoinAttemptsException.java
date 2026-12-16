package edu.eci.arsw.raceflow.realtime.exception;

/** Thrown when an athlete has tried too many nonexistent room codes in a short time. */
public class TooManyJoinAttemptsException extends RuntimeException {
    public TooManyJoinAttemptsException(String message) {
        super(message);
    }
}
