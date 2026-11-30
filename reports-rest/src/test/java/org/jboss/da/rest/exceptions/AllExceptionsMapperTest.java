package org.jboss.da.rest.exceptions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.ExecutionException;

import jakarta.ws.rs.core.Response;

import org.jboss.da.communication.pnc.PncUnavailableException;
import org.jboss.da.communication.repository.api.RepositoryException;
import org.jboss.da.communication.repository.api.RepositoryUnavailableException;
import org.jboss.da.model.rest.ErrorMessage;
import org.jboss.da.products.impl.ProductException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

public class AllExceptionsMapperTest {

    private final AllExceptionsMapper mapper = new AllExceptionsMapper();

    @BeforeEach
    void setLogger() {
        mapper.log = LoggerFactory.getLogger(AllExceptionsMapper.class);
    }

    @Test
    void anUnavailablePncIsA503EvenWhenWrapped() {
        Exception wrapped = new ExecutionException(
                new ProductException(
                        new PncUnavailableException(
                                "PNC is unavailable (HTTP 503)",
                                new RuntimeException("HTTP 503"))));

        Response response = mapper.toResponse(wrapped);

        assertEquals(503, response.getStatus());
        assertEquals("30", String.valueOf(response.getHeaderString("Retry-After")));
        assertEquals(ErrorMessage.ErrorType.COMMUNICATION_FAIL, ((ErrorMessage) response.getEntity()).getErrorType());
    }

    @Test
    void anUnavailableRepositoryIsA503() {
        Response response = mapper
                .toResponse(new RepositoryUnavailableException("Indy answered HTTP 503", new RuntimeException()));

        assertEquals(503, response.getStatus());
        assertEquals("30", String.valueOf(response.getHeaderString("Retry-After")));
    }

    @Test
    void otherRepositoryErrorsStayBadGateway() {
        Response response = mapper
                .toResponse(new RepositoryException("PNC answered 500", new RuntimeException("HTTP 500")));

        assertEquals(502, response.getStatus());
    }
}
