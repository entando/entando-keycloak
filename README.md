# Entando Keycloak Theme
This repository contains a Keycloak instance with some custom Entando themes that change the appearance of:

* Keycloak SSO login screen
* Keycloak admin console

For more info about Keycloak themes, see the [official docs](https://www.keycloak.org/docs/latest/server_development/#_themes).

The image is based on Keycloak 26.8.4 (Java 21).

## Run
In order to run locally using Keycloak:

```
docker compose up --build keycloak
```

No file needs to be changed for the base configuration:

| | |
|---|---|
| Admin console | http://localhost:8081/auth/admin |
| Admin user | `admin` / `qwe123` |
| Database | embedded `dev-file` (H2), stored in the `keycloak-data` volume |
| Default theme | `entando` |

Data (realms, users, ...) is kept in the `keycloak-data` volume, so it survives the container rebuilds.
To start from scratch, remove the volume with `docker compose down -v`.
A volume created with Keycloak 24 is migrated at the first start and can't be used with the previous image anymore.

To use an external database, set the `DB_*` (or `KC_DB*`) variables listed in `docker-compose.yml`.

### Configuration
`convert-vars.sh` maps the variables used by the Entando operator to the Keycloak 26 options:

| Variables | Keycloak option |
|-----------|-----------------|
| `SSO_ADMIN_USERNAME`/`SSO_ADMIN_PASSWORD`, `KEYCLOAK_USER`/`KEYCLOAK_PASSWORD` or `KEYCLOAK_ADMIN`/`KEYCLOAK_ADMIN_PASSWORD` | `KC_BOOTSTRAP_ADMIN_USERNAME`/`KC_BOOTSTRAP_ADMIN_PASSWORD` (admin user created at the first start) |
| `PROXY_ADDRESS_FORWARDING=true` | `KC_PROXY_HEADERS=xforwarded` (the option `KC_PROXY` does not exist anymore) |
| `SERVER_SERVLET_CONTEXT_PATH` (default `/auth`) | `KC_HTTP_RELATIVE_PATH` |
| `DB_VENDOR`, `DB_ADDR`, `DB_PORT`, `DB_DATABASE`, `DB_USERNAME`, `DB_PASSWORD`, `DB_SCHEMA`, `JDBC_PARAMS` | `KC_DB`, `KC_DB_URL_*`, `KC_DB_USERNAME`, `KC_DB_PASSWORD`, `KC_DB_SCHEMA` |

The hostname v1 options (`KC_HOSTNAME_URL`, `KC_HOSTNAME_ADMIN_URL`, `KC_HOSTNAME_PORT`, `KC_HOSTNAME_STRICT_HTTPS`, ...) were removed by Keycloak 26:
use `KC_HOSTNAME` (full URL) and `KC_HOSTNAME_ADMIN`. When enabled (`KC_HEALTH_ENABLED`, `KC_METRICS_ENABLED`), health checks and metrics are
served on the management port `9000`.

Upgrading from the 7.5.2 image (Keycloak 24.0.5), the database schema is migrated automatically at the first start and the migration
can't be undone: back up the database first.

## Entando compatibility: the `entando-compat` provider
`providers/entando-compat` is built into `/opt/keycloak/providers` and keeps the Entando components working with Keycloak 26 without
changing them:

* `/auth/js/keycloak.js` (and `keycloak.min.js`, `keycloak-authz.js`): a copy of the JavaScript adapter served by Keycloak 24.0.5
  (keycloak-js 24.0.5, Apache License 2.0), no longer served by Keycloak 26 and loaded by the login fragments and widgets of the de-app.
* Configuration of the realms, with standard mappers and client scopes of Keycloak. It is applied at startup and when a realm is created
  (what is removed from the admin console is added again at the next startup):
  * the mappers `nonce` and `session_state` in the client scope `basic`: these claims were removed by Keycloak 25 and are required by
    keycloak-js older than 24 (app-builder);
  * the client scope `kc-admin-api` to the clients whose service account has any role of `realm-management` (the de-app and the plugins that
    ask for it in the bundle descriptor), also when the role is granted later;
  * the mapper `Audience <client id>` in the client scope `basic` for the clients whose service account has the role `realm-admin` (the
    de-app), also when the role is granted later.

### Audience checks
Keycloak 26.8 accepts in the Admin REST API only the tokens issued with the client scope `kc-admin-api`, and lets a client introspect only the
tokens that have it in the audience. The configuration above covers the Entando components. Other integrations have to be configured in the
admin console:

* a client that calls the Admin REST API with the token of a user, or with a service account of the realm `master`: add the client scope
  `kc-admin-api` to the client;
* a client, other than the de-app, that introspects the tokens issued to other clients: add a mapper of type *Audience* with its client id.

Where this is not possible, the checks can be disabled for all the realms and clients, as in Keycloak 24, by setting these variables on the
container (`spec.environmentVariables` of `EntandoKeycloakServer`). It is less secure: any client can introspect any token, and a token issued
to any client can be used to call the Admin REST API with the roles of its user.

```
KC_SPI_ADMIN__AUDIENCE_CHECK_ENABLED=false
KC_SPI_LOGIN_PROTOCOL__OPENID_CONNECT__ALLOW_TOKEN_INTROSPECTION_WITHOUT_AUDIENCE_CHECK=true
```

## Two-factor authentication: the `entando-mfa` theme
The `entando-mfa` login theme extends `entando` and adds Entando-styled pages for multi-factor authentication:

| Page | Template |
|------|----------|
| Sign in with a one-time code (OTP) | `login-otp.ftl` |
| Authenticator app setup (QR code / manual key) | `login-config-totp.ftl` |
| Sign-in method selection ("Try another way") | `select-authenticator.ftl` |
| OTP removal during credential reset | `login-reset-otp.ftl` |
| Passkey (WebAuthn) sign in, registration and errors | `webauthn-authenticate.ftl`, `webauthn-register.ftl`, `webauthn-error.ftl` |
| Recovery codes | `login-recovery-authn-code-config.ftl`, `login-recovery-authn-code-input.ftl` |

All the other pages (username/password, password update, ...) are inherited from the `entando` theme.

The theme only changes the look of the pages: 2FA is enabled by the realm authentication flow.
`scripts/configure-mfa.sh` (requires `curl` and `jq`) configures a realm through the Admin REST API.
The realm must already exist: a new local instance only has the `master` realm, create the `entando` realm
from the admin console (*Create realm*) before running the examples below.

```
# OTP asked only to users that configured an authenticator app (built-in "browser" flow)
scripts/configure-mfa.sh -s http://localhost:8081/auth -r entando -m optional -u admin -p qwe123

# OTP mandatory for every user: users without an authenticator are asked to configure it at the next sign in
# (the other second factors of the flow, passkeys and recovery codes, are not offered anymore)
scripts/configure-mfa.sh -s http://localhost:8081/auth -r entando -m required -u admin -p qwe123

# back to the "entando" theme and the built-in "browser" flow
scripts/configure-mfa.sh -s http://localhost:8081/auth -r entando -m disabled -u admin -p qwe123
```

The same can be done manually from the admin console:
1. *Realm settings → Themes → Login theme*: `entando-mfa`.
2. *Authentication → Required actions*: `Configure OTP` enabled.
3. For mandatory 2FA: duplicate the `browser` flow, set the `Conditional OTP` sub-flow (`Conditional 2FA` in the realms created by
   Keycloak 26) and its `OTP Form` to *Required* and bind the new flow as *Browser flow*.

Users can add or remove authenticators from the account console (*Account security → Signing in*).

## Troubleshooting
To properly display theme changes, stop Keycloak, then

```
docker compose up --build keycloak
```

If anything goes wrong, remove the container and the locally built image, then build again
(add `-v` to `down` to remove the data too):

```
docker compose down --rmi local
docker compose up --build keycloak
```
