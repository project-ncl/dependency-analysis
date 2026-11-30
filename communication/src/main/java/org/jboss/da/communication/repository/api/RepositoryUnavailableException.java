package org.jboss.da.communication.repository.api;

/**
 * A remote repository (PNC, Indy, Artifactory) is temporarily unable to answer (overloaded or restarting). Reported to
 * clients as 503, so that they retry later or with smaller requests instead of failing.
 */
public class RepositoryUnavailableException extends RepositoryException {

    public RepositoryUnavailableException(String message) {
        super(message);
    }

    public RepositoryUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

    /** HTTP statuses that mean "try again later"; 502 included because routers answer it while a service restarts. */
    public static boolean isTransientStatus(int status) {
        return status == 429 || status == 502 || status == 503 || status == 504;
    }
}
