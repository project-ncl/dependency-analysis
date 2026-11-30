package org.jboss.da.common.util;

public final class Throwables {

    private Throwables() {
    }

    /** First throwable in the cause chain (including {@code e} itself) of the given type, or null. */
    public static <T extends Throwable> T causeOfType(Throwable e, Class<T> type) {
        for (Throwable t = e; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (type.isInstance(t)) {
                return type.cast(t);
            }
        }
        return null;
    }
}
