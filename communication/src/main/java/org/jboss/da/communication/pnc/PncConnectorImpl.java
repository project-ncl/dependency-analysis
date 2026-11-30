package org.jboss.da.communication.pnc;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.ProcessingException;

import org.jboss.da.common.lookup.LookupMode;
import org.jboss.da.common.util.Throwables;
import org.jboss.da.communication.repository.api.RepositoryException;
import org.jboss.da.model.rest.GA;
import org.jboss.pnc.client.ArtifactClient;
import org.jboss.pnc.client.Configuration;
import org.jboss.pnc.client.RemoteCollection;
import org.jboss.pnc.client.RemoteResourceException;
import org.jboss.pnc.common.logging.MDCUtils;
import org.jboss.pnc.dto.response.ArtifactInfo;
import org.jboss.pnc.enums.RepositoryType;
import org.slf4j.Logger;

/**
 * @author <a href="mailto:pkocandr@redhat.com">Petr Kocandrle</a>
 */
@ApplicationScoped
public class PncConnectorImpl implements PncConnector {

    @Inject
    Logger log;

    private String pncUrl;

    @Inject
    public PncConnectorImpl(org.jboss.da.common.config.Configuration daConfig) {
        pncUrl = daConfig.pncUrl();
    }

    private Collection<ArtifactInfo> getArtifacts(String identifierPattern, RepositoryType repoType, LookupMode mode)
            throws RepositoryException {
        // getAll() reads every page, so the client can be closed right after it
        try (ArtifactClient artifactClient = getArtifactClient()) {
            RemoteCollection<ArtifactInfo> artCollection = artifactClient.getAllFiltered(
                    identifierPattern,
                    mode.getArtifactQualities(),
                    repoType,
                    mode.getBuildCategories());
            return artCollection.getAll();
        } catch (RemoteResourceException ex) {
            if (isTransient(ex.getStatus())) {
                // expected while PNC is busy and retried by the client: no stack trace
                log.warn("PNC at {} is unavailable (HTTP {})", pncUrl, ex.getStatus());
                throw new PncUnavailableException(
                        "PNC is unavailable at " + pncUrl + " (HTTP " + ex.getStatus() + ")",
                        ex);
            }
            log.error("Caught error when reading artifacts from PNC from {}", pncUrl, ex);
            throw new RepositoryException("Error when reading artifacts from PNC from " + pncUrl, ex);
        } catch (ProcessingException ex) {
            // the generated client only wraps HTTP errors: connection failures and timeouts surface here
            if (Throwables.causeOfType(ex, IOException.class) != null) {
                log.warn("Cannot reach PNC at {}: {}", pncUrl, ex.getMessage());
                throw new PncUnavailableException("PNC cannot be reached at " + pncUrl, ex);
            }
            log.error("Caught error when reading artifacts from PNC from {}", pncUrl, ex);
            throw new RepositoryException("Error when reading artifacts from PNC from " + pncUrl, ex);
        }
    }

    // 502 included: routers and proxies answer it while PNC restarts
    private static boolean isTransient(int status) {
        return status == 429 || status == 502 || status == 503 || status == 504;
    }

    @Override
    public List<String> getMavenVersions(GA ga, LookupMode mode) throws RepositoryException {
        String identifierPattern = ga.getGroupId() + ':' + ga.getArtifactId() + ":pom:*";
        Collection<ArtifactInfo> arts = getArtifacts(identifierPattern, RepositoryType.MAVEN, mode);

        List<String> versions = new ArrayList<>(arts.size());
        for (ArtifactInfo art : arts) {
            String[] parts = art.getIdentifier().split(":");
            if (parts.length == 4) {
                // TODO filtering by target repository if necessary
                versions.add(parts[3]);
            } else {
                log.error("Cannot read version for artifact with identifier {}", art.getIdentifier());
            }
        }
        return versions;
    }

    @Override
    public List<String> getNpmVersions(String packageName, LookupMode mode) throws RepositoryException {
        String identifierPattern = packageName + ":*";
        Collection<ArtifactInfo> arts = getArtifacts(identifierPattern, RepositoryType.NPM, mode);

        List<String> versions = new ArrayList<>(arts.size());
        for (ArtifactInfo art : arts) {
            String[] parts = art.getIdentifier().split(":");
            if (parts.length == 2) {
                // TODO filtering by target repository if necessary
                versions.add(parts[1]);
            } else {
                log.error("Cannot read version for artifact with identifier {}", art.getIdentifier());
            }
        }
        return versions;
    }

    ArtifactClient getArtifactClient() {
        URI uri = URI.create(pncUrl);

        Configuration config = getClientConfig(uri.getScheme(), uri.getHost(), uri.getPort());

        return new ArtifactClient(config);
    }

    private Configuration getClientConfig(String protocol, String host, int port) {
        Configuration.ConfigurationBuilder builder = Configuration.builder();
        builder.protocol(protocol);
        builder.host(host);
        builder.port(port == -1 ? null : port);

        builder.mdcToHeadersMappings(MDCUtils.HEADER_KEY_MAPPING);

        return builder.build();
    }

}
