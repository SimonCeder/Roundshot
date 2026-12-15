package com.roundshot.core;

/** Engine exception types. A rejected command never partially mutates state. */
public final class Exceptions {
    private Exceptions() {}

    /** The command is not legal in the current state; message says why. */
    public static class IllegalCommandException extends RuntimeException {
        public IllegalCommandException(String message) { super(message); }
    }

    /**
     * Resolving this would need a chart/terrain/SSR value that is unknown ("?") or
     * absent in the data. The engine refuses rather than guessing a value.
     */
    public static class UnknownDataException extends RuntimeException {
        public UnknownDataException(String message) { super(message); }
    }

    /** A core rule sequence that is explicitly not implemented yet (see plan section in message). */
    public static class UnimplementedRuleException extends RuntimeException {
        public UnimplementedRuleException(String message) { super(message); }
    }
}
