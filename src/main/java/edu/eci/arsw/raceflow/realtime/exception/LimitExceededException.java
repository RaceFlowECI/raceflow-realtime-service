package edu.eci.arsw.raceflow.realtime.exception;

/** Thrown when a request would exceed a cap on in-memory rooms, members or invitations. */
public class LimitExceededException extends RuntimeException {

    /** @param message user-facing explanation */
    public LimitExceededException(String message) {
        super(message);
    }
}
