package org.jboss.da.communication.rt;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.xml.bind.JAXBException;

import org.jboss.da.common.CommunicationException;
import org.jboss.da.common.config.Configuration;
import org.jboss.da.common.logging.UserLog;
import org.jboss.da.communication.pom.model.MavenProject;
import org.jboss.da.communication.repository.MetadataFileParser;
import org.jboss.da.communication.repository.api.RepositoryConnector;
import org.jboss.da.communication.repository.api.RepositoryException;
import org.jboss.da.communication.repository.api.RepositoryUnavailableException;
import org.jboss.da.model.rest.GA;
import org.jboss.da.model.rest.GAV;
import org.jboss.pnc.api.enums.RepositoryType;
import org.jboss.pnc.common.log.MDCUtils;
import org.slf4j.Logger;

import io.quarkus.arc.lookup.LookupIfProperty;

@Artifactory
@ApplicationScoped
@LookupIfProperty(name = "da.repository-manager-support", stringValue = "ARTIFACTORY")
public class ArtifactoryConnector implements RepositoryConnector {

    private final Logger log;

    private final Logger userLog;

    private final Configuration.Artifactory rtConfiguration;

    private final MetadataFileParser parser;

    private final HttpClient httpClient;

    public ArtifactoryConnector(
            Logger log,
            @UserLog Logger userLog,
            Configuration configuration,
            MetadataFileParser parser) {
        this.log = log;
        this.userLog = userLog;
        this.rtConfiguration = configuration.artifactory();
        this.parser = parser;
        this.httpClient = HttpClient.newBuilder().connectTimeout(configuration.artifactory().requestTimeout()).build();
    }

    @Override
    public List<String> getVersionsOfGA(GA ga) throws RepositoryException {
        String query = repositoryPath(
                RepositoryType.MAVEN,
                ga.getGroupId().replace(".", "/") + "/" + ga.getArtifactId());
        try {
            userLog.info("Retrieving versions for maven artifacts {} from {}", ga, query);

            HttpResponse<InputStream> connection = makeRequest(query);
            if (!isSuccessful(connection, query)) {
                log.debug("Maven metadata for {} not found (404). Assuming empty version list.", ga);
                return Collections.emptyList();
            }
            List<String> versions;
            try (InputStream in = connection.body()) {
                versions = parser.parseMavenMetadata(in).getVersioning().getVersions().getVersion();
            } catch (JAXBException e) {
                throw new RepositoryException(
                        "Failed to parse metadata file. RT status code: " + connection.statusCode(),
                        e);
            }

            log.debug(
                    "Maven metadata for {} found. Response: {}. Versions: {}",
                    ga,
                    connection.statusCode(),
                    versions);

            return versions;
        } catch (RepositoryException e) {
            throw e;
        } catch (IOException | CommunicationException e) {
            log.debug("Failed to obtain versions for {} from repository on url {}", ga, query, e);
            throw new RepositoryException(
                    "Failed to obtain versions for " + ga + " from repository on url " + query,
                    e);
        }
    }

    @Override
    public List<String> getVersionsOfNpm(String packageName) throws RepositoryException {
        String query = repositoryPath(RepositoryType.NPM, packageName);
        try {
            userLog.info("Retrieving versions for npm artifacts {} from {}", packageName, query);
            log.info("Retrieving npm metadata for {} from {}", packageName, query);

            HttpResponse<InputStream> connection = makeRequest(query);
            if (!isSuccessful(connection, query)) {
                log.debug("Npm metadata for {} not found (404). Assuming empty version list.", packageName);
                return Collections.emptyList();
            }

            Set<String> versions;
            try (InputStream in = connection.body()) {
                versions = parser.parseNpmMetadata(in).getVersions().keySet();
            }

            log.debug(
                    "Npm metadata for {} found. Response: {}. Versions: {}",
                    packageName,
                    connection.statusCode(),
                    versions);

            return new ArrayList<>(versions);
        } catch (IOException e) {
            log.debug("Failed to obtain versions for {} from repository on url {}", packageName, query, e);
            throw new RepositoryException(
                    "Failed to obtain versions for " + packageName + " from repository on url " + query,
                    e);
        }
    }

    @Override
    @Deprecated
    public Optional<MavenProject> getPom(GAV gav) throws RepositoryException {
        throw new UnsupportedOperationException("Unused.");
    }

    @Override
    @Deprecated
    public Optional<InputStream> getPomStream(GAV gav) throws RepositoryException {
        throw new UnsupportedOperationException("Unused.");
    }

    @Override
    @Deprecated
    public boolean doesGAVExistInPublicRepo(GAV gav) throws RepositoryException {
        throw new UnsupportedOperationException("Unused.");
    }

    private String repositoryPath(RepositoryType type, String path) {
        StringBuilder query = new StringBuilder();
        query.append("/artifactory/");
        query.append(rtConfiguration.groups().get(type)).append('/');
        query.append(path).append('/');
        query.append(switch (type) {
            case MAVEN -> "maven-metadata.xml";
            case NPM -> "package.json";
            case COCOA_POD, GENERIC_PROXY, DISTRIBUTION_ARCHIVE, RPM ->
                throw new UnsupportedOperationException("Not supported.");
        });
        return query.toString();
    }

    private HttpResponse<InputStream> makeRequest(String path) throws IOException {
        for (int attempt = 0;; attempt++) {
            if (attempt > 0) {
                sleep(Math.min((1L << attempt) * 100L, 5000L), path);
            }
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .GET()
                    .uri(rtConfiguration.url().get().resolve(path))
                    .timeout(rtConfiguration.requestTimeout())
                    .header("Authorization", "Bearer " + rtConfiguration.accessToken().get());

            MDCUtils.getHeadersFromMDC().forEach(builder::setHeader);

            HttpResponse<InputStream> response;
            try {
                response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                throw interrupted(path, e);
            }
            int status = response.statusCode();
            if (!isRetryable(status) || attempt >= rtConfiguration.requestRetries()) {
                return response;
            }
            // release the connection of the discarded answer
            response.body().close();
            log.warn("Request to {} failed with status {}, retrying...", path, status);
        }
    }

    private static boolean isRetryable(int status) {
        return status == 500 || RepositoryUnavailableException.isTransientStatus(status);
    }

    /**
     * True for a 2xx answer, false for 404. Any other answer is closed and reported, so that error pages never reach
     * the metadata parsers.
     */
    private static boolean isSuccessful(HttpResponse<InputStream> response, String path)
            throws IOException, RepositoryException {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return true;
        }
        response.body().close();
        if (status == 404) {
            return false;
        }
        String message = "Artifactory answered HTTP " + status + " for " + path;
        if (RepositoryUnavailableException.isTransientStatus(status)) {
            throw new RepositoryUnavailableException(message);
        }
        throw new RepositoryException(message);
    }

    private static void sleep(long millis, String path) throws InterruptedIOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw interrupted(path, e);
        }
    }

    private static InterruptedIOException interrupted(String path, InterruptedException e) {
        Thread.currentThread().interrupt();
        InterruptedIOException ex = new InterruptedIOException("Interrupted while requesting " + path);
        ex.initCause(e);
        return ex;
    }
}
