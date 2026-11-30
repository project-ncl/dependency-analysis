package org.jboss.da.communication.pnc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import org.jboss.da.common.config.Configuration;
import org.jboss.da.common.lookup.LookupMode;
import org.jboss.da.communication.repository.api.RepositoryException;
import org.jboss.da.model.rest.GA;
import org.jboss.pnc.client.ArtifactClient;
import org.jboss.pnc.enums.ArtifactQuality;
import org.jboss.pnc.enums.BuildCategory;
import org.jboss.pnc.enums.RepositoryType;
import org.jboss.pnc.quarkus.client.auth.runtime.PNCClientAuth;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

public class PncConnectorImplTest {

    private static final LookupMode MODE = LookupMode.builder()
            .name("test")
            .artifactQualities(EnumSet.of(ArtifactQuality.NEW))
            .buildCategories(EnumSet.of(BuildCategory.STANDARD))
            .build();

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void allPagesAreReadBeforeTheClientIsClosed() throws Exception {
        List<ArtifactClient> clients = new ArrayList<>();
        PncConnectorImpl connector = connector(exchange -> {
            boolean secondPage = exchange.getRequestURI().getQuery().contains("pageIndex=1");
            send(
                    exchange,
                    200,
                    "application/json",
                    page(secondPage ? 1 : 0, secondPage ? "g:a:pom:2.0" : "g:a:pom:1.0"));
        });

        PncConnectorImpl recording = recordClients(connector, clients);

        assertEquals(List.of("1.0", "2.0"), recording.getMavenVersions(new GA("g", "a"), MODE));
        assertEquals(1, clients.size());
        verify(clients.get(0), atLeastOnce()).close();
    }

    @Test
    void theClientIsClosedWhenPncFails() throws Exception {
        List<ArtifactClient> clients = new ArrayList<>();
        PncConnectorImpl connector = recordClients(
                connector(exchange -> send(exchange, 503, "text/html", "<html>busy</html>")),
                clients);

        assertThrows(PncUnavailableException.class, () -> connector.getMavenVersions(new GA("g", "a"), MODE));
        assertEquals(1, clients.size());
        verify(clients.get(0), atLeastOnce()).close();
    }

    @Test
    void closingTheClientAlsoClosesTheProxyThatSendsRequests() throws Exception {
        String singlePage = "{\"pageIndex\":0,\"pageSize\":1,\"totalPages\":1,\"totalHits\":0,\"content\":[]}";
        PncConnectorImpl connector = connector(exchange -> send(exchange, 200, "application/json", singlePage));
        ArtifactClient client = connector.getArtifactClient();

        client.close();

        // a closed proxy refuses to send, while ClientBase.close() alone leaves it working
        assertThrows(
                Exception.class,
                () -> client.getAllFiltered("g:a:pom:*", MODE.getArtifactQualities(), RepositoryType.MAVEN).getAll());
    }

    @Test
    void aBadGatewayIsReportedAsUnavailable() throws Exception {
        PncConnectorImpl connector = connector(
                exchange -> send(exchange, 502, "text/html", "<html>bad gateway</html>"));

        assertThrows(PncUnavailableException.class, () -> connector.getMavenVersions(new GA("g", "a"), MODE));
    }

    @Test
    void anUnavailablePncIsReportedAsUnavailable() throws Exception {
        PncConnectorImpl connector = connector(exchange -> send(exchange, 503, "text/html", "<html>busy</html>"));

        assertThrows(PncUnavailableException.class, () -> connector.getMavenVersions(new GA("g", "a"), MODE));
    }

    @Test
    void otherPncErrorsAreNotReportedAsUnavailable() throws Exception {
        PncConnectorImpl connector = connector(exchange -> send(exchange, 500, "text/html", "<html>error</html>"));

        RepositoryException e = assertThrows(
                RepositoryException.class,
                () -> connector.getMavenVersions(new GA("g", "a"), MODE));
        assertFalse(e instanceof PncUnavailableException);
    }

    @Test
    void anUnreachablePncIsReportedAsUnavailable() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        PncConnectorImpl connector = connector("http://127.0.0.1:" + closedPort + "/pnc-rest/v2");

        assertThrows(PncUnavailableException.class, () -> connector.getMavenVersions(new GA("g", "a"), MODE));
    }

    private static String page(int index, String identifier) {
        return "{\"pageIndex\":" + index + ",\"pageSize\":1,\"totalPages\":2,\"totalHits\":2,"
                + "\"content\":[{\"id\":\"" + (index + 1) + "\",\"identifier\":\"" + identifier + "\"}]}";
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private PncConnectorImpl connector(Handler handler) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler::handle);
        server.start();
        return connector("http://127.0.0.1:" + server.getAddress().getPort() + "/pnc-rest/v2");
    }

    private PncConnectorImpl connector(String pncUrl) throws Exception {
        Configuration config = mock(Configuration.class);
        when(config.pncUrl()).thenReturn(pncUrl);
        PncConnectorImpl connector = new PncConnectorImpl(config) {
            @Override
            org.jboss.pnc.client.Configuration.ConfigurationBuilder clientConfig(
                    String protocol,
                    String host,
                    int port) {
                // the client's own retries would only slow the error tests down
                return super.clientConfig(protocol, host, port).maxRetries(0);
            }
        };
        connector.log = LoggerFactory.getLogger(PncConnectorImpl.class);
        PNCClientAuth auth = mock(PNCClientAuth.class);
        when(auth.getLDAPCredentials()).thenReturn(new PNCClientAuth.LDAPCredentials("user", "password"));
        connector.pncClientAuth = auth;
        return connector;
    }

    /** Wraps every client the connector creates in a spy, so tests can verify it is closed. */
    private static PncConnectorImpl recordClients(PncConnectorImpl connector, List<ArtifactClient> clients) {
        PncConnectorImpl recording = new PncConnectorImpl(mock(Configuration.class)) {
            @Override
            ArtifactClient getArtifactClient() {
                ArtifactClient client = spy(connector.getArtifactClient());
                clients.add(client);
                return client;
            }
        };
        recording.log = connector.log;
        return recording;
    }

    private static void send(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
