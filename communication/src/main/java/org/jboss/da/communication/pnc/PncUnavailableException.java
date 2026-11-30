package org.jboss.da.communication.pnc;

import org.jboss.da.communication.repository.api.RepositoryException;

/**
 * PNC is temporarily unable to answer (overloaded or restarting). Reported to clients as 503, so that they retry
 * later or with smaller requests instead of failing.
 */
public class PncUnavailableException extends RepositoryException {

    public PncUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

}
