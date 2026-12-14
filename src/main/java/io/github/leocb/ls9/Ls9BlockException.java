package io.github.leocb.ls9;

/**
 * A bulk block failed verification. The console never acknowledges a restore,
 * so the sender reads the block back and compares it; this exception names the
 * exact module and number that did not match, timed out or was otherwise
 * rejected.
 */
public class Ls9BlockException extends Ls9Exception {
    private static final long serialVersionUID = 1L;

    private final String module;
    private final int number;
    private final boolean timeout;

    public Ls9BlockException(String module, int number, boolean timeout, String message) {
        super(message);
        this.module = module;
        this.number = number;
        this.timeout = timeout;
    }

    public Ls9BlockException(String module, int number, boolean timeout, String message,
                              Throwable cause) {
        super(message, cause);
        this.module = module;
        this.number = number;
        this.timeout = timeout;
    }

    public String module() {
        return module;
    }

    public int number() {
        return number;
    }

    /** True when the console did not answer the verification read-back. */
    public boolean isTimeout() {
        return timeout;
    }

    /** {@code "MODULE #number"} for progress messages and tests. */
    public String blockLabel() {
        return module.trim() + " #" + number;
    }
}
