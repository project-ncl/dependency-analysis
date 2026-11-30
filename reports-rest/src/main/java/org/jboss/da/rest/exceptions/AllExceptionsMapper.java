package org.jboss.da.rest.exceptions;

import static org.jboss.da.model.rest.ErrorMessage.ErrorType.COMMUNICATION_FAIL;
import static org.jboss.da.model.rest.ErrorMessage.ErrorType.ILLEGAL_ARGUMENTS;
import static org.jboss.da.model.rest.ErrorMessage.ErrorType.NO_RELATIONSHIP_FOUND;
import static org.jboss.da.model.rest.ErrorMessage.ErrorType.POM_ANALYSIS;
import static org.jboss.da.model.rest.ErrorMessage.ErrorType.SCM_ENDPOINT;
import static org.jboss.da.model.rest.ErrorMessage.ErrorType.UNEXPECTED_SERVER_ERR;

import java.util.NoSuchElementException;

import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

import org.jboss.da.common.CommunicationException;
import org.jboss.da.common.util.Throwables;
import org.jboss.da.communication.pom.PomAnalysisException;
import org.jboss.da.communication.repository.api.RepositoryException;
import org.jboss.da.communication.repository.api.RepositoryUnavailableException;
import org.jboss.da.model.rest.ErrorMessage;
import org.jboss.da.scm.api.ScmException;
import org.jboss.da.validation.ValidationException;
import org.slf4j.Logger;

@Provider
public class AllExceptionsMapper implements ExceptionMapper<Exception> {

    private static final int RETRY_AFTER_SECONDS = 30;

    @Inject
    Logger log;

    @Override
    public Response toResponse(Exception e) {
        // lookups wrap it (ExecutionException, ProductException): look through the causes
        RepositoryUnavailableException unavailable = Throwables.causeOfType(e, RepositoryUnavailableException.class);
        if (unavailable != null) {
            log.warn(
                    "Remote repository is unavailable, answering 503 so that the client retries: {}",
                    unavailable.getMessage());
            return Response.status(Response.Status.SERVICE_UNAVAILABLE)
                    .header("Retry-After", RETRY_AFTER_SECONDS)
                    .entity(
                            new ErrorMessage(
                                    COMMUNICATION_FAIL,
                                    "Remote repository is temporarily unavailable",
                                    unavailable.getMessage()))
                    .build();
        }
        if (e instanceof ValidationException) { // order of tests is important
            return ((ValidationException) e).getResponse();
        } else if (e instanceof NoSuchElementException) {
            return handleException("No relationship found", NO_RELATIONSHIP_FOUND, Response.Status.NOT_FOUND, e);
        } else if (e instanceof RepositoryException) {
            return handleException(
                    "Communication with remote repository failed",
                    COMMUNICATION_FAIL,
                    Response.Status.BAD_GATEWAY,
                    e);
        } else if (e instanceof CommunicationException) {
            return handleException("Exception thrown when communicating with external service", COMMUNICATION_FAIL, e);
        } else if (e instanceof PomAnalysisException) {
            return handleException("Exception thrown in POM analysis", POM_ANALYSIS, e);
        } else if (e instanceof ScmException) {
            return handleException("Exception thrown in SCM analysis", SCM_ENDPOINT, e);
        } else if (e instanceof IllegalArgumentException) {
            return handleException("Illegal arguments exception", ILLEGAL_ARGUMENTS, Response.Status.BAD_REQUEST, e);
        } else {
            return handleException("Unknown error while handling request", UNEXPECTED_SERVER_ERR, e);
        }
    }

    private Response handleException(String message, ErrorMessage.ErrorType errorType, Exception e) {
        return handleException(message, errorType, Response.Status.INTERNAL_SERVER_ERROR, e);
    }

    private Response handleException(
            String message,
            ErrorMessage.ErrorType errorType,
            Response.Status status,
            Exception e) {
        log.error(message, e);
        return Response.status(status).entity(new ErrorMessage(errorType, message, e.getMessage())).build();
    }
}
