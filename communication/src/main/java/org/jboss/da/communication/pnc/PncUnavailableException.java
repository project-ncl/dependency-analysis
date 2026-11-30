package org.jboss.da.communication.pnc;

import org.jboss.da.communication.repository.api.RepositoryUnavailableException;

/**
 * PNC is temporarily unable to answer (overloaded or restarting).
 */
public class PncUnavailableException extends RepositoryUnavailableException {

    public PncUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }

}
