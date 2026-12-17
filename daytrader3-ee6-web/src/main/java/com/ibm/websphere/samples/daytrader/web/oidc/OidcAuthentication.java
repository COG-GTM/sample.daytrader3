/**
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package com.ibm.websphere.samples.daytrader.web.oidc;

import java.net.URI;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jwt.JWT;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.AuthorizationCodeGrant;
import com.nimbusds.oauth2.sdk.AuthorizationResponse;
import com.nimbusds.oauth2.sdk.ResponseType;
import com.nimbusds.oauth2.sdk.Scope;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.TokenResponse;
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic;
import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.openid.connect.sdk.AuthenticationRequest;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponse;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponseParser;
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator;

/**
 * OpenID Connect relying party for DayTrader.
 *
 * Identity is always taken from the claims of an ID token that has been
 * validated against the provider's JWKS (signature, issuer, audience, expiry).
 * The token is either presented as an {@code Authorization: Bearer} header or
 * obtained through the authorization code flow started at {@code /oidc/login}.
 *
 * Configuration comes from the environment: {@code OIDC_ISSUER},
 * {@code OIDC_CLIENT_ID} and {@code OIDC_CLIENT_SECRET}.
 */
public class OidcAuthentication {

    public static final String ISSUER_ENV = "OIDC_ISSUER";
    public static final String CLIENT_ID_ENV = "OIDC_CLIENT_ID";
    public static final String CLIENT_SECRET_ENV = "OIDC_CLIENT_SECRET";

    public static final String CALLBACK_PATH = "/oidc/callback";

    static final String ID_TOKEN_ATTR = "oidc.idToken";
    static final String STATE_ATTR = "oidc.state";
    static final String NONCE_ATTR = "oidc.nonce";

    private static final String BEARER_PREFIX = "Bearer ";
    private static final int HTTP_TIMEOUT_MS = 5000;

    private static volatile OidcAuthentication instance;

    private final ClientID clientID;
    private final Secret clientSecret;
    private final OIDCProviderMetadata provider;
    private final IDTokenValidator validator;

    public OidcAuthentication(ClientID clientID, Secret clientSecret,
            OIDCProviderMetadata provider, IDTokenValidator validator) {
        this.clientID = clientID;
        this.clientSecret = clientSecret;
        this.provider = provider;
        this.validator = validator;
    }

    /**
     * Returns the relying party configured from the OIDC_* environment
     * variables, resolving the provider metadata on first use.
     */
    public static OidcAuthentication getInstance() {
        OidcAuthentication result = instance;
        if (result == null) {
            synchronized (OidcAuthentication.class) {
                result = instance;
                if (result == null) {
                    result = fromEnvironment(System.getenv());
                    instance = result;
                }
            }
        }
        return result;
    }

    static OidcAuthentication fromEnvironment(Map<String, String> env) {
        Issuer issuer = new Issuer(requireEnv(env, ISSUER_ENV));
        ClientID clientID = new ClientID(requireEnv(env, CLIENT_ID_ENV));
        Secret clientSecret = new Secret(requireEnv(env, CLIENT_SECRET_ENV));
        try {
            OIDCProviderMetadata provider = OIDCProviderMetadata.resolve(issuer, HTTP_TIMEOUT_MS, HTTP_TIMEOUT_MS);
            JWKSource<SecurityContext> keys = JWKSourceBuilder.create(provider.getJWKSetURI().toURL(),
                    new DefaultResourceRetriever(HTTP_TIMEOUT_MS, HTTP_TIMEOUT_MS)).build();
            IDTokenValidator validator = new IDTokenValidator(issuer, clientID,
                    new JWSVerificationKeySelector<SecurityContext>(JWSAlgorithm.RS256, keys), null);
            return new OidcAuthentication(clientID, clientSecret, provider, validator);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to resolve OpenID provider metadata for " + issuer, e);
        }
    }

    private static String requireEnv(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalStateException(name + " must be set to enable OpenID Connect login");
        }
        return value.trim();
    }

    /**
     * Returns the DayTrader user ID of the authenticated caller: the {@code sub}
     * claim of a validated ID token, or null when the request carries no valid token.
     */
    public String currentUser(HttpServletRequest req) {
        IDTokenClaimsSet claims = currentClaims(req);
        return claims == null ? null : claims.getSubject().getValue();
    }

    IDTokenClaimsSet currentClaims(HttpServletRequest req) {
        String header = req.getHeader("Authorization");
        if (header != null && header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            return validate(header.substring(BEARER_PREFIX.length()).trim(), null);
        }
        HttpSession session = req.getSession(false);
        if (session == null) {
            return null;
        }
        String idToken = (String) session.getAttribute(ID_TOKEN_ATTR);
        IDTokenClaimsSet claims = idToken == null ? null : validate(idToken, null);
        if (idToken != null && claims == null) {
            session.removeAttribute(ID_TOKEN_ATTR);
        }
        return claims;
    }

    /**
     * Builds the authorization request URI the browser is redirected to, and
     * remembers the state and nonce needed to validate the callback.
     */
    public URI startLogin(HttpServletRequest req) {
        State state = new State();
        Nonce nonce = new Nonce();
        HttpSession session = req.getSession(true);
        session.setAttribute(STATE_ATTR, state.getValue());
        session.setAttribute(NONCE_ATTR, nonce.getValue());
        return new AuthenticationRequest.Builder(new ResponseType(ResponseType.Value.CODE),
                new Scope("openid", "profile", "email"), clientID, callbackURI(req))
                .endpointURI(provider.getAuthorizationEndpointURI())
                .state(state)
                .nonce(nonce)
                .build()
                .toURI();
    }

    /**
     * Completes the authorization code flow: checks the state, exchanges the
     * code for tokens with the client secret, validates the ID token (including
     * the nonce) and binds it to the caller. Returns the DayTrader user ID.
     */
    public String completeLogin(HttpServletRequest req) throws OidcAuthenticationException {
        HttpSession session = req.getSession(false);
        if (session == null) {
            throw new OidcAuthenticationException("No login in progress");
        }
        String expectedState = (String) session.getAttribute(STATE_ATTR);
        String expectedNonce = (String) session.getAttribute(NONCE_ATTR);

        AuthorizationCode code;
        try {
            URI callback = URI.create(req.getRequestURL() + "?" + (req.getQueryString() == null ? "" : req.getQueryString()));
            AuthorizationResponse response = AuthorizationResponse.parse(callback);
            if (expectedState == null || response.getState() == null
                    || !expectedState.equals(response.getState().getValue())) {
                throw new OidcAuthenticationException("OIDC state mismatch");
            }
            session.removeAttribute(STATE_ATTR);
            session.removeAttribute(NONCE_ATTR);
            if (!response.indicatesSuccess()) {
                throw new OidcAuthenticationException("OIDC login failed: "
                        + response.toErrorResponse().getErrorObject().getDescription());
            }
            code = response.toSuccessResponse().getAuthorizationCode();
        } catch (OidcAuthenticationException e) {
            throw e;
        } catch (Exception e) {
            throw new OidcAuthenticationException("Invalid OIDC callback", e);
        }

        String idToken;
        try {
            TokenRequest tokenRequest = new TokenRequest(provider.getTokenEndpointURI(),
                    new ClientSecretBasic(clientID, clientSecret),
                    new AuthorizationCodeGrant(code, callbackURI(req)));
            HTTPRequest httpRequest = tokenRequest.toHTTPRequest();
            httpRequest.setConnectTimeout(HTTP_TIMEOUT_MS);
            httpRequest.setReadTimeout(HTTP_TIMEOUT_MS);
            TokenResponse tokenResponse = OIDCTokenResponseParser.parse(httpRequest.send());
            if (!tokenResponse.indicatesSuccess()) {
                throw new OidcAuthenticationException("OIDC token request failed: "
                        + tokenResponse.toErrorResponse().getErrorObject().getDescription());
            }
            idToken = ((OIDCTokenResponse) tokenResponse.toSuccessResponse())
                    .getOIDCTokens().getIDTokenString();
        } catch (OidcAuthenticationException e) {
            throw e;
        } catch (Exception e) {
            throw new OidcAuthenticationException("OIDC token request failed", e);
        }

        IDTokenClaimsSet claims = validate(idToken, expectedNonce == null ? null : new Nonce(expectedNonce));
        if (claims == null || expectedNonce == null) {
            throw new OidcAuthenticationException("OIDC ID token failed validation");
        }
        session.invalidate();
        req.getSession(true).setAttribute(ID_TOKEN_ATTR, idToken);
        return claims.getSubject().getValue();
    }

    /** Drops the caller's ID token so later requests are unauthenticated. */
    public void logout(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }

    IDTokenClaimsSet validate(String idToken, Nonce expectedNonce) {
        try {
            JWT jwt = JWTParser.parse(idToken);
            return validator.validate(jwt, expectedNonce);
        } catch (Exception e) {
            return null;
        }
    }

    static URI callbackURI(HttpServletRequest req) {
        StringBuilder uri = new StringBuilder();
        uri.append(req.getScheme()).append("://").append(req.getServerName());
        int port = req.getServerPort();
        boolean defaultPort = ("http".equals(req.getScheme()) && port == 80)
                || ("https".equals(req.getScheme()) && port == 443);
        if (!defaultPort) {
            uri.append(':').append(port);
        }
        uri.append(req.getContextPath()).append(CALLBACK_PATH);
        return URI.create(uri.toString());
    }
}
