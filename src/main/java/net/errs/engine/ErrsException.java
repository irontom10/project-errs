package net.errs.engine;

/**
 * Base type for all engine failures. Engine code throws only ErrsException
 * subclasses; callers never see raw SQLException for business errors.
 *
 * <p>Subclass semantics:
 * <ul>
 *   <li>{@link Validation} — input rejected (bad quantity, negative amount,
 *       unknown reference). Nothing was written.</li>
 *   <li>{@link NotFound} — referenced entity does not exist (or is not
 *       visible under the current shop scope); renders as HTTP 404.</li>
 *   <li>{@link State} — operation not allowed in the current entity state
 *       (complete an already-completed WO, allocate to a void invoice).</li>
 *   <li>{@link Duplicate} — replay/second submission detected for an
 *       operation that must be idempotent (re-post guard, payment replay).</li>
 *   <li>{@link Mapping} — account-map slot missing or invalid. The engine
 *       never silently falls back to a default account (kb/08 §5.4).</li>
 *   <li>{@link Invariant} — an accounting invariant would be violated
 *       (unbalanced entry, allocation over balance). Transaction rolls back.</li>
 * </ul>
 */
public class ErrsException extends RuntimeException {

    public ErrsException(String message) {
        super(message);
    }

    public ErrsException(String message, Throwable cause) {
        super(message, cause);
    }

    /** Input rejected; nothing written. */
    public static class Validation extends ErrsException {
        public Validation(String message) { super(message); }
        public Validation(String message, Throwable cause) { super(message, cause); }
    }

    /** Referenced entity does not exist / is not visible. */
    public static class NotFound extends ErrsException {
        public NotFound(String message) { super(message); }
        public NotFound(String message, Throwable cause) { super(message, cause); }
    }

    /** Entity state does not permit the operation. */
    public static class State extends ErrsException {
        public State(String message) { super(message); }
    }

    /** Duplicate submission of an idempotency-guarded operation. */
    public static class Duplicate extends ErrsException {
        public Duplicate(String message) { super(message); }
    }

    /** Required account-mapping slot missing; no silent fallback. */
    public static class Mapping extends ErrsException {
        public Mapping(String message) { super(message); }
    }

    /** Accounting invariant violation; enclosing transaction must roll back. */
    public static class Invariant extends ErrsException {
        public Invariant(String message) { super(message); }
        public Invariant(String message, Throwable cause) { super(message, cause); }
    }
}
