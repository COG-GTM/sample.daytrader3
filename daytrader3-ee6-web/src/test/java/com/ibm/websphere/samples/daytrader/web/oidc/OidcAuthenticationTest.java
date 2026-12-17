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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;

import org.junit.Before;
import org.junit.Test;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.openid.connect.sdk.SubjectType;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator;

public class OidcAuthenticationTest {

    private static final String ISSUER = "https://idp.example.test";
    private static final String CLIENT_ID = "daytrader";

    private RSAKey signingKey;
    private OidcAuthentication oidc;

    @Before
    public void setUp() throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("test").generate();
        OIDCProviderMetadata provider = new OIDCProviderMetadata(new Issuer(ISSUER),
                Collections.singletonList(SubjectType.PUBLIC), URI.create(ISSUER + "/jwks"));
        provider.setAuthorizationEndpointURI(URI.create(ISSUER + "/authorize"));
        provider.setTokenEndpointURI(URI.create(ISSUER + "/token"));
        IDTokenValidator validator = new IDTokenValidator(new Issuer(ISSUER), new ClientID(CLIENT_ID),
                JWSAlgorithm.RS256, new JWKSet(signingKey.toPublicJWK()));
        oidc = new OidcAuthentication(new ClientID(CLIENT_ID), new Secret("test-only"), provider, validator);
    }

    @Test
    public void bearerTokenWithValidClaimsYieldsPreferredUsername() throws Exception {
        String token = idToken(claims().claim("preferred_username", "uid:0").build(), signingKey);
        assertEquals("uid:0", oidc.currentUser(request("Bearer " + token, null)));
    }

    @Test
    public void subjectIsUsedWithoutPreferredUsername() throws Exception {
        String token = idToken(claims().build(), signingKey);
        assertEquals("uid:7", oidc.currentUser(request("Bearer " + token, null)));
    }

    @Test
    public void validTokenBoundToSessionIsAccepted() throws Exception {
        HttpSession session = session();
        session.setAttribute(OidcAuthentication.ID_TOKEN_ATTR, idToken(claims().build(), signingKey));
        assertEquals("uid:7", oidc.currentUser(request(null, session)));
    }

    @Test
    public void expiredTokenIsRejectedAndUnbound() throws Exception {
        HttpSession session = session();
        Date past = new Date(System.currentTimeMillis() - 3600 * 1000L);
        session.setAttribute(OidcAuthentication.ID_TOKEN_ATTR,
                idToken(claims().expirationTime(past).issueTime(past).build(), signingKey));
        assertNull(oidc.currentUser(request(null, session)));
        assertNull(session.getAttribute(OidcAuthentication.ID_TOKEN_ATTR));
    }

    @Test
    public void wrongAudienceIsRejected() throws Exception {
        String token = idToken(claims().audience("someone-else").build(), signingKey);
        assertNull(oidc.currentUser(request("Bearer " + token, null)));
    }

    @Test
    public void wrongIssuerIsRejected() throws Exception {
        String token = idToken(claims().issuer("https://evil.example.test").build(), signingKey);
        assertNull(oidc.currentUser(request("Bearer " + token, null)));
    }

    @Test
    public void untrustedSignatureIsRejected() throws Exception {
        RSAKey otherKey = new RSAKeyGenerator(2048).keyID("test").generate();
        String token = idToken(claims().build(), otherKey);
        assertNull(oidc.currentUser(request("Bearer " + token, null)));
    }

    @Test
    public void noTokenMeansNoUser() {
        assertNull(oidc.currentUser(request(null, null)));
        assertNull(oidc.currentUser(request("Bearer not-a-jwt", null)));
    }

    @Test
    public void callbackWithMismatchedStateIsRejected() {
        HttpSession session = session();
        session.setAttribute(OidcAuthentication.STATE_ATTR, "expected");
        session.setAttribute(OidcAuthentication.NONCE_ATTR, "nonce");
        try {
            oidc.completeLogin(request(null, session, "code=abc&state=forged"));
            fail("state mismatch must be rejected");
        } catch (OidcAuthenticationException expected) {
            assertNull(session.getAttribute(OidcAuthentication.ID_TOKEN_ATTR));
        }
    }

    @Test
    public void startLoginTargetsProviderWithStateAndNonce() {
        HttpSession session = session();
        URI uri = oidc.startLogin(request(null, session));
        String query = uri.getQuery();
        assertEquals(ISSUER + "/authorize", uri.getScheme() + "://" + uri.getHost() + uri.getPath());
        assertEquals(true, query.contains("state=" + session.getAttribute(OidcAuthentication.STATE_ATTR)));
        assertEquals(true, query.contains("nonce=" + session.getAttribute(OidcAuthentication.NONCE_ATTR)));
        assertEquals(true, query.contains("client_id=" + CLIENT_ID));
    }

    @Test
    public void missingEnvironmentFailsFast() {
        Map<String, String> env = new HashMap<String, String>();
        env.put(OidcAuthentication.ISSUER_ENV, ISSUER);
        env.put(OidcAuthentication.CLIENT_ID_ENV, CLIENT_ID);
        try {
            OidcAuthentication.fromEnvironment(env);
            fail("missing OIDC_CLIENT_SECRET must be rejected");
        } catch (IllegalStateException expected) {
            assertEquals(true, expected.getMessage().contains(OidcAuthentication.CLIENT_SECRET_ENV));
        }
    }

    private static JWTClaimsSet.Builder claims() {
        Date now = new Date();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience(CLIENT_ID)
                .subject("uid:7")
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 300 * 1000L));
    }

    private static String idToken(JWTClaimsSet claims, RSAKey key) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static HttpSession session() {
        final Map<String, Object> attributes = new HashMap<String, Object>();
        return (HttpSession) Proxy.newProxyInstance(HttpSession.class.getClassLoader(),
                new Class<?>[] { HttpSession.class }, new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if (name.equals("getAttribute")) {
                            return attributes.get(args[0]);
                        } else if (name.equals("setAttribute")) {
                            attributes.put((String) args[0], args[1]);
                        } else if (name.equals("removeAttribute")) {
                            attributes.remove(args[0]);
                        } else if (name.equals("invalidate")) {
                            attributes.clear();
                        }
                        return null;
                    }
                });
    }

    private static HttpServletRequest request(String authorization, HttpSession session) {
        return request(authorization, session, null);
    }

    private static HttpServletRequest request(final String authorization, final HttpSession session,
            final String query) {
        return (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[] { HttpServletRequest.class }, new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if (name.equals("getHeader")) {
                            return "Authorization".equals(args[0]) ? authorization : null;
                        } else if (name.equals("getSession")) {
                            return session;
                        } else if (name.equals("getScheme")) {
                            return "http";
                        } else if (name.equals("getServerName")) {
                            return "localhost";
                        } else if (name.equals("getServerPort")) {
                            return 9083;
                        } else if (name.equals("getContextPath")) {
                            return "/daytrader";
                        } else if (name.equals("getRequestURL")) {
                            return new StringBuffer("http://localhost:9083/daytrader/oidc/callback");
                        } else if (name.equals("getQueryString")) {
                            return query;
                        }
                        return null;
                    }
                });
    }
}
