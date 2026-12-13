package Project.Exceptions;

/**
 * JA 31559488 - 12/11/2026
 * Base class for expected player-action failures
 * shown to the client requesting it.
 */
public abstract class IT114CustomException extends Exception {

    protected IT114CustomException(String message) {
        super(message);
    }
}
