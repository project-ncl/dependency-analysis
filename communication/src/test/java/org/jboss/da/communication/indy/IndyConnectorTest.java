package org.jboss.da.communication.indy;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;

import java.util.List;

import org.jboss.da.common.CommunicationException;
import org.jboss.da.common.config.Configuration;
import org.jboss.da.common.logging.UserLog;
import org.jboss.da.communication.indy.impl.IndyConnectorImpl;
import org.jboss.da.communication.pom.api.PomAnalyzer;
import org.jboss.da.communication.repository.MetadataFileParser;
import org.jboss.da.communication.repository.api.RepositoryException;
import org.jboss.da.communication.repository.api.RepositoryUnavailableException;
import org.jboss.da.model.rest.GA;
import org.jboss.da.model.rest.GAV;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.MockitoAnnotations;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.Logger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;

/**
 *
 * @author Honza Brázdil &lt;jbrazdil@redhat.com&gt;
 */
@ExtendWith(MockitoExtension.class)
@WireMockTest(httpPort = 8082)
public class IndyConnectorTest {

    @Mock
    private Logger log;

    @Mock
    @UserLog
    private Logger userLog;

    @Mock
    private Configuration daConfiguration;

    @Mock
    private PomAnalyzer pomAnalyzer;

    @Spy
    private ObjectMapper mapper = new ObjectMapper();

    @InjectMocks
    private MetadataFileParser parser = Mockito.spy(MetadataFileParser.class);

    @InjectMocks
    private IndyConnectorImpl indyConnector;

    private AutoCloseable object;

    private Configuration.Indy indy;

    private static final String REDHAT3 = "1.9.13.redhat-3";

    private static final String REDHAT2 = "1.9.13.redhat-2";

    private static final String REDHAT5 = "1.9.9.redhat-5";

    private static final GA GA = new GA("foo.bar", "baz");

    private static final String FOOBAR_MAVEN_METADATA = """
            <?xml version="1.0" encoding="UTF-8"?>
            <metadata>
              <groupId>foo.bar</groupId>
              <artifactId>baz</artifactId>
              <versioning>
                <latest>1.9.13.redhat-3</latest>
                <release>1.9.13.redhat-3</release>
                <versions>
                  <version>1.9.9.redhat-5</version>
                  <version>1.9.13.redhat-2</version>
                  <version>1.9.13.redhat-3</version>
                </versions>
                <lastUpdated>20171203034828</lastUpdated>
              </versioning>
            </metadata>""";

    @BeforeEach
    void stubConfiguration() throws ReflectiveOperationException {
        indy = Mockito.mock(Configuration.Indy.class);
        lenient().when(daConfiguration.indy()).thenReturn(indy);
        lenient().when(indy.indyUrl()).thenReturn("http://localhost:8082");
        lenient().when(indy.indyGroup()).thenReturn("DA-TEST-GROUP");
        lenient().when(indy.indyGroupPublic()).thenReturn("DA-PUBLIC-TEST-GROUP");
        lenient().when(indy.indyRequestTimeout()).thenReturn(30000);
        lenient().when(indy.indyRequestRetries()).thenReturn(10);

        indyConnector = new IndyConnectorImpl(daConfiguration);
        object = MockitoAnnotations.openMocks(this);
    }

    @AfterEach
    void finish() throws Exception {
        object.close();
    }

    @Test
    public void testGetVersionsOfGA() throws CommunicationException {
        stubFor(
                get(urlEqualTo("/api/content/maven/group/DA-TEST-GROUP/foo/bar/baz/maven-metadata.xml")).willReturn(
                        aResponse().withStatus(200)
                                .withHeader("Content-Type", "text/xml")
                                .withBody(FOOBAR_MAVEN_METADATA)));

        List<String> versionsOfGA = indyConnector.getVersionsOfGA(GA);

        // verify
        assertTrue(
                WireMock.findUnmatchedRequests().isEmpty(),
                "Unmatched requests: " + WireMock.findUnmatchedRequests());
        assertEquals(3, versionsOfGA.size());
        assertTrue(versionsOfGA.contains(REDHAT5));
        assertTrue(versionsOfGA.contains(REDHAT2));
        assertTrue(versionsOfGA.contains(REDHAT3));
    }

    @Test
    public void testGetVersionsOfNpm() throws CommunicationException {
        stubFor(
                get(urlEqualTo("/api/content/npm/group/DA-TEST-GROUP/jquery/package.json")).willReturn(
                        aResponse().withStatus(200)
                                .withHeader("Content-Type", "application/json")
                                .withBodyFile("jquery-package.json")));

        List<String> versionsOfGA = indyConnector.getVersionsOfNpm("jquery");

        // verify
        assertTrue(
                WireMock.findUnmatchedRequests().isEmpty(),
                "Unmatched requests: " + WireMock.findUnmatchedRequests());
        assertEquals(9, versionsOfGA.size());
        assertTrue(versionsOfGA.contains("1.12.1"));
        assertTrue(versionsOfGA.contains("1.5.1"));
        assertTrue(versionsOfGA.contains("1.6.2"));
        assertTrue(versionsOfGA.contains("2.2.3"));
        assertTrue(versionsOfGA.contains("3.0.0"));
        assertTrue(versionsOfGA.contains("3.0.0-alpha1"));
        assertTrue(versionsOfGA.contains("3.0.0-beta1"));
        assertTrue(versionsOfGA.contains("3.0.0-rc1"));
        assertTrue(versionsOfGA.contains("3.1.0"));
    }

    private static final String GA_METADATA_URL = "/api/content/maven/group/DA-TEST-GROUP/foo/bar/baz/maven-metadata.xml";

    @Test
    public void transientErrorsAreRetried() throws CommunicationException {
        stubFor(
                get(urlEqualTo(GA_METADATA_URL)).inScenario("restart")
                        .whenScenarioStateIs(STARTED)
                        .willReturn(aResponse().withStatus(503))
                        .willSetStateTo("up"));
        stubFor(
                get(urlEqualTo(GA_METADATA_URL)).inScenario("restart")
                        .whenScenarioStateIs("up")
                        .willReturn(aResponse().withStatus(200).withBody(FOOBAR_MAVEN_METADATA)));

        assertEquals(3, indyConnector.getVersionsOfGA(GA).size());
        WireMock.verify(2, getRequestedFor(urlEqualTo(GA_METADATA_URL)));
    }

    @Test
    public void anUnavailableIndyIsReportedAsUnavailable() {
        lenient().when(indy.indyRequestRetries()).thenReturn(1);
        stubFor(get(urlEqualTo(GA_METADATA_URL)).willReturn(aResponse().withStatus(429).withBody("slow down")));

        assertThrows(RepositoryUnavailableException.class, () -> indyConnector.getVersionsOfGA(GA));
        WireMock.verify(2, getRequestedFor(urlEqualTo(GA_METADATA_URL)));
    }

    @Test
    public void otherErrorsAreNotRetriedNorReportedAsUnavailable() {
        stubFor(get(urlEqualTo(GA_METADATA_URL)).willReturn(aResponse().withStatus(403).withBody("denied")));

        RepositoryException e = assertThrows(RepositoryException.class, () -> indyConnector.getVersionsOfGA(GA));
        assertFalse(e instanceof RepositoryUnavailableException);
        WireMock.verify(1, getRequestedFor(urlEqualTo(GA_METADATA_URL)));
    }

    @Test
    public void aMissingMetadataFileIsAnEmptyVersionList() throws CommunicationException {
        stubFor(get(urlEqualTo(GA_METADATA_URL)).willReturn(aResponse().withStatus(404).withBody("not found")));

        assertTrue(indyConnector.getVersionsOfGA(GA).isEmpty());
    }

    @Test
    public void aMissingPomDoesNotExist() throws CommunicationException {
        stubFor(
                get(urlEqualTo("/api/content/maven/group/DA-PUBLIC-TEST-GROUP/foo/bar/baz/1.0/baz-1.0.pom"))
                        .willReturn(aResponse().withStatus(404)));

        assertFalse(indyConnector.doesGAVExistInPublicRepo(new GAV("foo.bar", "baz", "1.0")));
    }
}
