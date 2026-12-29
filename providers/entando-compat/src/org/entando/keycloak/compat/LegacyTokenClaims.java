package org.entando.keycloak.compat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.jboss.logging.Logger;
import org.keycloak.Config;
import org.keycloak.events.Event;
import org.keycloak.events.EventListenerProvider;
import org.keycloak.events.EventListenerProviderFactory;
import org.keycloak.events.admin.AdminEvent;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RealmModel.RealmPostCreateEvent;
import org.keycloak.models.RoleModel.RoleGrantedEvent;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.models.utils.PostMigrationEvent;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.protocol.oidc.mappers.NonceBackwardsCompatibleMapper;
import org.keycloak.protocol.oidc.mappers.SessionStateMapper;
import org.keycloak.protocol.oidc.mappers.SubMapper;

/**
 * Puts back in the tokens the claims "nonce" and "session_state", removed by Keycloak 25 and required by the versions of keycloak-js older
 * than 24, that are used by app-builder. The related mappers are added to the scope "basic" of every realm, both at startup and when a new
 * realm is created, so nothing depends on the names of realms and clients. At the same moments it applies {@link RealmAdminClients}.
 */
public class LegacyTokenClaims implements EventListenerProviderFactory, EventListenerProvider {

    private static final Logger LOG = Logger.getLogger(LegacyTokenClaims.class);

    @Override
    public void postInit(KeycloakSessionFactory factory) {
        factory.register(event -> {
            if (event instanceof PostMigrationEvent) {
                KeycloakModelUtils.runJobInTransactionWithResult(factory,
                        session -> session.realms().getRealmsStream().map(RealmModel::getId).toList())
                        .forEach(id -> addMappers(factory, id));
            } else if (event instanceof RealmPostCreateEvent created) {
                addMappers(created.getCreatedRealm());
                RealmAdminClients.configureAll(created.getKeycloakSession(), created.getCreatedRealm());
            } else if (event instanceof RoleGrantedEvent granted) {
                RealmAdminClients.onRoleGranted(granted);
            }
        });
    }

    private void addMappers(KeycloakSessionFactory factory, String realmId) {
        try {
            KeycloakModelUtils.runJobInTransaction(factory, session -> {
                RealmModel realm = session.realms().getRealm(realmId);
                session.getContext().setRealm(realm);
                addMappers(realm);
                RealmAdminClients.configureAll(session, realm);
            });
        } catch (RuntimeException e) {
            // never prevent the startup, another node could have just done the same
            LOG.warnf(e, "Unable to configure the realm %s for Entando", realmId);
        }
    }

    private void addMappers(RealmModel realm) {
        ClientScopeModel basic = KeycloakModelUtils.getClientScopeByName(realm, OIDCLoginProtocolFactory.BASIC_SCOPE);
        if (basic == null || basic.getProtocolMappersStream().noneMatch(m -> SubMapper.PROVIDER_ID.equals(m.getProtocolMapper()))) {
            LOG.warnf("Realm %s: the scope 'basic' was not created by Keycloak, legacy claims not added", realm.getName());
            return;
        }
        addMapper(realm, basic, NonceBackwardsCompatibleMapper.create("Nonce backwards compatible"));
        addMapper(realm, basic, SessionStateMapper.create("Session State (session_state)", true, true, false, true));
    }

    private void addMapper(RealmModel realm, ClientScopeModel scope, ProtocolMapperModel mapper) {
        if (scope.getProtocolMappersStream().noneMatch(m -> mapper.getProtocolMapper().equals(m.getProtocolMapper()))
                && scope.getProtocolMapperByName(OIDCLoginProtocol.LOGIN_PROTOCOL, mapper.getName()) == null) {
            // the id is always the same, so that two nodes starting together can't create two mappers
            mapper.setId(UUID.nameUUIDFromBytes((scope.getId() + mapper.getProtocolMapper()).getBytes(StandardCharsets.UTF_8)).toString());
            scope.addProtocolMapper(mapper);
            LOG.infof("Realm %s: added the mapper '%s' to the scope '%s'", realm.getName(), mapper.getName(), scope.getName());
        }
    }

    @Override
    public String getId() {
        return "entando-legacy-token-claims";
    }

    @Override
    public EventListenerProvider create(KeycloakSession session) {
        return this;
    }

    @Override
    public void init(Config.Scope config) {
        // nothing to configure
    }

    @Override
    public void onEvent(Event event) {
        // only the lifecycle of the factory is used
    }

    @Override
    public void onEvent(AdminEvent event, boolean includeRepresentation) {
        // only the lifecycle of the factory is used
    }

    @Override
    public void close() {
        // nothing to close
    }
}
