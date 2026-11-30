package org.jboss.da.communication.indy.impl;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.xml.bind.JAXBException;

import org.jboss.da.common.CommunicationException;
import org.jboss.da.common.config.Configuration;
import org.jboss.da.common.logging.UserLog;
import org.jboss.da.common.util.Urls;
import org.jboss.da.communication.indy.Indy;
import org.jboss.da.communication.pom.api.PomAnalyzer;
import org.jboss.da.communication.pom.model.MavenProject;
import org.jboss.da.communication.repository.MetadataFileParser;
import org.jboss.da.communication.repository.api.RepositoryConnector;
import org.jboss.da.communication.repository.api.RepositoryException;
import org.jboss.da.communication.repository.api.RepositoryUnavailableException;
import org.jboss.da.communication.repository.model.VersionResponse;
import org.jboss.da.model.rest.GA;
import org.jboss.da.model.rest.GAV;
import org.jboss.pnc.common.log.MDCUtils;
import org.slf4j.Logger;

import io.quarkus.arc.lookup.LookupIfProperty;

@Indy
@ApplicationScoped
@LookupIfProperty(name = "da.repository-manager-support", stringValue = "INDY")
public class IndyConnectorImpl implements RepositoryConnector {

    @Inject
    private Logger log;

    @Inject
    @UserLog
    private Logger userLog;

    private final Configuration configuration;

    @Inject
    private PomAnalyzer pomAnalyzer;

    @Inject
    private MetadataFileParser parser;

    @Inject
    public IndyConnectorImpl(Configuration configuration) {
        this.configuration = configuration;
    }

    @Override
    public List<String> getVersionsOfGA(GA ga) throws RepositoryException {
        String query = repositoryLink("maven", ga.getGroupId().replace(".", "/") + "/" + ga.getArtifactId());

        try {
            userLog.info("Retrieving versions for maven artifacts " + ga + " from " + query);
            HttpURLConnection connection = getResponse(query);

            final List<String> versions = parseMetadataFile(connection).getVersioning().getVersions().getVersion();
            log.debug(
                    "Maven metadata for {} found. Response: {}. Versions: {}",
                    ga,
                    connection.getResponseCode(),
                    versions);
            return versions;
        } catch (FileNotFoundException ex) {
            log.debug("Maven metadata for {} not found. Assuming empty version list.", ga);
            return Collections.emptyList();
        } catch (RepositoryException e) {
            throw e;
        } catch (IOException | CommunicationException e) {
            log.debug("Failed to obtain versions for " + ga + " from repository on url " + query, e);
            throw new RepositoryException(
                    "Failed to obtain versions for " + ga + " from repository on url " + query,
                    e);
        }
    }

    @Override
    public List<String> getVersionsOfNpm(String packageName) throws RepositoryException {
        String query = repositoryLink("npm", packageName);
        try {
            userLog.info("Retrieving versions for npm artifacts " + packageName + " from " + query);
            log.info("Retrieving npm metadata for " + packageName + " from " + query);
            HttpURLConnection connection = getResponse(query);

            Set<String> versions;
            try (InputStream stream = connection.getInputStream()) {
                versions = parser.parseNpmMetadata(stream).getVersions().keySet();
            }
            log.debug(
                    "Npm metadata for {} found. Response: {}. Versions: {}",
                    packageName,
                    connection.getResponseCode(),
                    versions);
            return new ArrayList<>(versions);
        } catch (FileNotFoundException ex) {
            log.debug("Npm metadata for {} not found. Assuming empty version list.", packageName);
            return Collections.emptyList();
        } catch (IOException e) {
            log.debug("Failed to obtain versions for " + packageName + " from repository on url " + query, e);
            throw new RepositoryException(
                    "Failed to obtain versions for " + packageName + " from repository on url " + query,
                    e);
        }
    }

    private String repositoryLink(String type, String path) {
        StringBuilder query = new StringBuilder();
        query.append(Urls.withoutTrailingSlash(configuration.indy().indyUrl()));
        query.append("/api/content/");
        query.append(type);
        query.append("/group/");
        query.append(configuration.indy().indyGroup()).append('/');
        query.append(path).append('/');
        switch (type) {
            case "maven": {
                query.append("maven-metadata.xml");
                break;
            }
            case "npm": {
                query.append("package.json");
                break;
            }
        }

        return query.toString();
    }

    /**
     * Connection whose answer is 2xx. Throws FileNotFoundException for 404/410, and closes and reports any other answer
     * once retries are exhausted.
     */
    private HttpURLConnection getResponse(String query) throws IOException, RepositoryException {
        int maxRetries = configuration.indy().indyRequestRetries();
        IOException lastException = null;
        int lastStatus = -1;

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            if (attempt > 0) {
                try {
                    long delay = Math.min((long) Math.pow(2, attempt) * 100L, 5000L);
                    Thread.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while retrying connection to " + query, e);
                }
            }

            HttpURLConnection connection;
            try {
                connection = (HttpURLConnection) new URL(query).openConnection();
                MDCUtils.getHeadersFromMDC().forEach(connection::addRequestProperty);
                connection.setConnectTimeout(configuration.indy().indyRequestTimeout());
                connection.setReadTimeout(configuration.indy().indyRequestTimeout());

                int responseCode = connection.getResponseCode();
                if (responseCode >= 200 && responseCode < 300) {
                    return connection;
                }
                discard(connection);
                if (responseCode == 404 || responseCode == 410) {
                    throw new FileNotFoundException(query);
                }
                if (!isRetryable(responseCode)) {
                    throw new RepositoryException("Indy answered HTTP " + responseCode + " for " + query);
                }
                lastException = null;
                lastStatus = responseCode;

                userLog.warn("Connection to: {} failed with status: {}. retrying...", query, responseCode);
                log.warn("Connection to: {} failed with status: {}. retrying...", query, responseCode);
            } catch (FileNotFoundException e) {
                throw e;
            } catch (IOException e) {
                lastException = e;
                userLog.warn("Connection to: {} failed with: {}. retrying...", query, e.getMessage());
                log.warn("Connection to: {} failed with: {}. retrying...", query, e.getMessage());
            }
        }

        if (lastException != null) {
            throw lastException;
        }
        String message = "Indy answered HTTP " + lastStatus + " for " + query + " after " + maxRetries + " retries";
        if (RepositoryUnavailableException.isTransientStatus(lastStatus)) {
            throw new RepositoryUnavailableException(message);
        }
        throw new RepositoryException(message);
    }

    private static boolean isRetryable(int status) {
        return status == 500 || RepositoryUnavailableException.isTransientStatus(status);
    }

    /** Reads nothing from an unwanted answer, but closes its body so that the connection is released. */
    private static void discard(HttpURLConnection connection) {
        try {
            InputStream error = connection.getErrorStream();
            if (error != null) {
                error.close();
            }
        } catch (IOException e) {
            // nothing left to release
        }
    }

    @Override
    public Optional<MavenProject> getPom(GAV gav) throws RepositoryException {
        Optional<InputStream> stream = getPomStream(gav);
        if (stream.isEmpty()) {
            return Optional.empty();
        }
        try (InputStream in = stream.get()) {
            return pomAnalyzer.readPom(in);
        } catch (IOException e) {
            throw new RepositoryException("Failed to read pom for " + gav, e);
        }
    }

    @Override
    public Optional<InputStream> getPomStream(GAV gav) throws RepositoryException {
        StringBuilder query = new StringBuilder();
        try {
            query.append(Urls.withoutTrailingSlash(configuration.indy().indyUrl()));
            query.append("/api/content/maven/group/");
            query.append(configuration.indy().indyGroupPublic()).append('/');
            query.append(gav.getGroupId().replace(".", "/")).append("/");
            query.append(gav.getArtifactId()).append('/');
            query.append(gav.getVersion()).append('/');
            query.append(gav.getArtifactId()).append('-').append(gav.getVersion()).append(".pom");

            HttpURLConnection connection = getResponse(query.toString());
            return Optional.of(connection.getInputStream());
        } catch (FileNotFoundException ex) {
            return Optional.empty();
        } catch (IOException e) {
            throw new RepositoryException("Failed to obtain pom for " + gav + " from repository on url " + query, e);
        }
    }

    @Override
    public boolean doesGAVExistInPublicRepo(GAV gav) throws RepositoryException {
        StringBuilder query = new StringBuilder();

        try {
            query.append(Urls.withoutTrailingSlash(configuration.indy().indyUrl()));
            query.append("/api/content/maven/group/");
            query.append(configuration.indy().indyGroupPublic()).append('/');
            query.append(gav.getGroupId().replace(".", "/")).append("/");
            query.append(gav.getArtifactId()).append('/');
            query.append(gav.getVersion()).append('/');
            query.append(gav.getArtifactId()).append("-").append(gav.getVersion()).append(".pom");

            try {
                getResponse(query.toString()).getInputStream().close();
                return true;
            } catch (FileNotFoundException e) {
                return false;
            }
        } catch (IOException e) {
            throw new RepositoryException(
                    "Failed to check existence of pom for " + gav + " in repository on url " + query,
                    e);
        }
    }

    private VersionResponse parseMetadataFile(URLConnection connection) throws IOException, CommunicationException {
        try (InputStream in = connection.getInputStream()) {
            return parser.parseMavenMetadata(in);
        } catch (JAXBException e) {
            throw new RepositoryException("Failed to parse metadata file", e);
        }
    }
}
