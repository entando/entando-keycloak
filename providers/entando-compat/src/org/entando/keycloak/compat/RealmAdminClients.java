package org.entando.keycloak.compat;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Predicate;
import org.jboss.logging.Logger;
import org.keycloak.models.AdminRoles;
import org.keycloak.models.ClientModel;
import org.keycloak.models.ClientScopeModel;
import org.keycloak.models.Constants;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.RoleModel;
import org.keycloak.models.RoleModel.RoleGrantedEvent;
import org.keycloak.models.UserModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.protocol.oidc.OIDCLoginProtocol;
import org.keycloak.protocol.oidc.OIDCLoginProtocolFactory;
import org.keycloak.protocol.oidc.mappers.AudienceProtocolMapper;

/**
 * Configures, for the audience checks added by Keycloak 26.8, the clients whose service account has roles of "realm-management":
 * <ul>
 * <li>any role (de-app and the plugins that ask for it in the bundle descriptor): the client gets the client scope "kc-admin-api", without
 * which the Admin REST API refuses its tokens. Keycloak assigns it only to its own clients;</li>
 * <li>"realm-admin" (de-app): the client is added to the audience of the tokens of the realm, otherwise it can't introspect the ones issued
 * to the other clients (app-builder, login fragments, micro frontends).</li>
 * </ul>
 * Only standard client scopes and mappers are used, so the result is visible in the admin console (what is removed there is added again at
 * the next startup). The clients are recognized by their roles, so nothing depends on the names of realms and clients.
 */
final class RealmAdminClients {

    private static final Logger LOG = Logger.getLogger(RealmAdminClients.class);

    private RealmAdminClients() {
    }

    /** Configures the clients that already have the roles: existing realms at startup, imported realms. */
    static void configureAll(KeycloakSession session, RealmModel realm) {
        realm.getClientsStream().filter(ClientModel::isServiceAccountsEnabled).toList().forEach(client -> {
            UserModel serviceAccount = session.users().getServiceAccount(client);
            if (serviceAccount != null) {
                configure(realm, client, serviceAccount::hasRole);
            }
        });
    }

    /** Configures a client when its service account gets the roles: the operator grants them after creating the client. */
    static void onRoleGranted(RoleGrantedEvent event) {
        String clientId = event.getUser().getServiceAccountClientLink();
        if (clientId == null) {
            return;
        }
        // not event.getRealm(): it is the realm of the request, that is another one (or null) while a realm is being imported
        RealmModel realm = event.getRole().getContainer() instanceof ClientModel owner ? owner.getRealm()
                : (RealmModel) event.getRole().getContainer();
        ClientModel client = realm.getClientById(clientId);
        if (client != null) {
            configure(realm, client, event.getRole()::hasRole);
        }
    }

    private static void configure(RealmModel realm, ClientModel client, Predicate<RoleModel> granted) {
        // missing in the master realm, where the clients of the other realms are managed by Keycloak
        ClientModel realmManagement = realm.getClientByClientId(Constants.REALM_MANAGEMENT_CLIENT_ID);
        if (realmManagement == null || realmManagement.getRolesStream().noneMatch(granted)) {
            return;
        }
        addAdminApiScope(realm, client);
        RoleModel realmAdmin = realmManagement.getRole(AdminRoles.REALM_ADMIN);
        if (realmAdmin != null && granted.test(realmAdmin)) {
            addToAudience(realm, client);
        }
    }

    private static void addAdminApiScope(RealmModel realm, ClientModel client) {
        ClientScopeModel scope = KeycloakModelUtils.getClientScopeByName(realm, Constants.KEYCLOAK_ADMIN_API_SCOPE);
        if (scope != null && !client.getClientScopes(true).containsKey(scope.getName())
                && !client.getClientScopes(false).containsKey(scope.getName())) {
            client.addClientScope(scope, true);
            LOG.infof("Realm %s: added the scope '%s' to the client '%s'", realm.getName(), scope.getName(), client.getClientId());
        }
    }

    private static void addToAudience(RealmModel realm, ClientModel client) {
        ClientScopeModel basic = KeycloakModelUtils.getClientScopeByName(realm, OIDCLoginProtocolFactory.BASIC_SCOPE);
        String name = "Audience " + client.getClientId();
        if (basic != null && basic.getProtocolMapperByName(OIDCLoginProtocol.LOGIN_PROTOCOL, name) == null) {
            ProtocolMapperModel mapper = AudienceProtocolMapper.createClaimMapper(name, client.getClientId(), null, true, false, true);
            // the id is always the same, so that two nodes starting together can't create two mappers
            mapper.setId(UUID.nameUUIDFromBytes((basic.getId() + name).getBytes(StandardCharsets.UTF_8)).toString());
            basic.addProtocolMapper(mapper);
            LOG.infof("Realm %s: added the client '%s' to the audience of the tokens", realm.getName(), client.getClientId());
        }
    }
}
